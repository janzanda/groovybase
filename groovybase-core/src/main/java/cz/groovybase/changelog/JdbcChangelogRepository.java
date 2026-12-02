package cz.groovybase.changelog;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

import cz.groovybase.jdbc.DatabasePlatform;
import cz.groovybase.jdbc.JdbcSchema;
import cz.groovybase.jdbc.JdbcTables;
import cz.groovybase.script.ScriptType;

/**
 * Changelog stored in a single table. The statements are portable SQL; the column types of the table
 * come from {@link JdbcSchema} and depend on the database.
 */
public class JdbcChangelogRepository implements ChangelogRepository {

    /** Default table name. */
    public static final String DEFAULT_TABLE = JdbcSchema.DEFAULT_CHANGELOG_TABLE;

    private static final Logger log = LoggerFactory.getLogger(JdbcChangelogRepository.class);

    private static final String COLUMNS = "SCRIPT_ID, SCRIPT_TYPE, DESCRIPTION, FILE_NAME, CHECKSUM,"
            + " STATUS, EXECUTED_AT, DURATION_MS, ERROR_MESSAGE, EXECUTED_BY, EXEC_COUNT";

    private final JdbcOperations jdbc;

    private final TransactionOperations bookkeeping;

    private final String table;

    private final boolean joinsScriptTransaction;

    private volatile DatabasePlatform platform;

    /** A changelog in the database the scripts' transactions run on. */
    public JdbcChangelogRepository(DataSource dataSource, String table) {
        this(dataSource, table, true);
    }

    /**
     * @param joinsScriptTransaction {@code false} if the data source is not the one the scripts'
     *                               transactions run on, see {@link #joinsScriptTransaction()}
     */
    public JdbcChangelogRepository(DataSource dataSource, String table, boolean joinsScriptTransaction) {
        this(new JdbcTemplate(dataSource), JdbcTables.newBookkeepingTransactions(dataSource), table,
                joinsScriptTransaction);
    }

    public JdbcChangelogRepository(JdbcOperations jdbc, TransactionOperations bookkeeping, String table) {
        this(jdbc, bookkeeping, table, true);
    }

    public JdbcChangelogRepository(JdbcOperations jdbc, TransactionOperations bookkeeping, String table,
            boolean joinsScriptTransaction) {
        this.jdbc = jdbc;
        this.bookkeeping = bookkeeping;
        this.table = JdbcTables.requireValidName(table);
        this.joinsScriptTransaction = joinsScriptTransaction;
    }

    @Override
    public boolean joinsScriptTransaction() {
        return this.joinsScriptTransaction;
    }

    @Override
    public void ensureTable() {
        JdbcTables.ensureExists(this.jdbc, this.bookkeeping, this.table,
                () -> JdbcSchema.changelogTable(DatabasePlatform.detect(this.jdbc), this.table));
        warnIfInMemory();
    }

    /**
     * A changelog in an in-memory database is gone with the process, so the next start runs every
     * script again. That is easy to overlook when nobody chose the database, for example when Spring
     * Boot set up an embedded one because no other was configured. The check is advice only: if the
     * driver does not tell where the database is, nothing is logged and the run goes on.
     */
    private void warnIfInMemory() {
        Database database;
        try {
            database = this.jdbc.execute((ConnectionCallback<Database>) connection -> {
                DatabaseMetaData metaData = connection.getMetaData();
                return new Database(metaData.getDatabaseProductName(), metaData.getURL());
            });
        }
        catch (DataAccessException ex) {
            log.debug("Cannot tell whether the database of table {} is in memory", this.table, ex);
            return;
        }
        if (database != null && JdbcTables.isInMemoryUrl(database.url())) {
            log.warn("The changelog table {} is in an in-memory database ({}). It is gone when the application"
                    + " stops, so every script runs again on the next start. If the scripts change anything that"
                    + " outlives the application, keep the changelog in a database that is stored on disk, or in a"
                    + " local file (groovybase.store=local).", this.table, database.productName());
        }
    }

    @Override
    public Map<String, ChangelogEntry> findAll() {
        return this.bookkeeping.execute(status -> {
            Map<String, ChangelogEntry> entries = new LinkedHashMap<>();
            this.jdbc.query("SELECT " + COLUMNS + " FROM " + this.table, rs -> {
                ChangelogEntry entry = entry(rs);
                entries.put(entry.scriptId(), entry);
            });
            return entries;
        });
    }

    /**
     * The entry of one script, read in a transaction of its own like {@link #findAll()}. Must not be
     * called while a script transaction is active.
     */
    public Optional<ChangelogEntry> find(String scriptId) {
        List<ChangelogEntry> found = this.bookkeeping.execute(status -> this.jdbc.query(
                "SELECT " + COLUMNS + " FROM " + this.table + " WHERE SCRIPT_ID = ?", (rs, row) -> entry(rs),
                scriptId));
        return found == null ? Optional.empty() : found.stream().findFirst();
    }

    private static ChangelogEntry entry(ResultSet rs) throws SQLException {
        String error = rs.getString("ERROR_MESSAGE");
        return new ChangelogEntry(rs.getString("SCRIPT_ID"), ScriptType.valueOf(rs.getString("SCRIPT_TYPE")),
                rs.getString("DESCRIPTION"), rs.getString("FILE_NAME"), rs.getString("CHECKSUM"),
                ExecutionStatus.valueOf(rs.getString("STATUS")), rs.getTimestamp("EXECUTED_AT").toInstant(),
                rs.getLong("DURATION_MS"), error, rs.getString("EXECUTED_BY"), rs.getInt("EXEC_COUNT"));
    }

    @Override
    public void record(ChangelogEntry entry) {
        Object[] values = { entry.type().name(), entry.description(), entry.fileName(), entry.checksum(),
                entry.status().name(), Timestamp.from(entry.executedAt()), entry.durationMs(), errorMessage(entry),
                entry.executedBy(), entry.scriptId() };
        int[] types = { Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.TIMESTAMP,
                Types.BIGINT, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR };
        int updated = this.jdbc.update("UPDATE " + this.table + " SET SCRIPT_TYPE = ?, DESCRIPTION = ?,"
                + " FILE_NAME = ?, CHECKSUM = ?, STATUS = ?, EXECUTED_AT = ?, DURATION_MS = ?, ERROR_MESSAGE = ?,"
                + " EXECUTED_BY = ?, EXEC_COUNT = EXEC_COUNT + 1 WHERE SCRIPT_ID = ?", values, types);
        if (updated == 0) {
            this.jdbc.update("INSERT INTO " + this.table + " (SCRIPT_TYPE, DESCRIPTION, FILE_NAME, CHECKSUM, STATUS,"
                    + " EXECUTED_AT, DURATION_MS, ERROR_MESSAGE, EXECUTED_BY, SCRIPT_ID, EXEC_COUNT)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)", values, types);
        }
    }

    /** The error message as the column of this database holds it, see {@link DatabasePlatform#maxVarcharBytes()}. */
    private String errorMessage(ChangelogEntry entry) {
        if (entry.errorMessage() == null) {
            return null;
        }
        DatabasePlatform detected = this.platform;
        if (detected == null) {
            detected = DatabasePlatform.detect(this.jdbc);
            this.platform = detected;
        }
        int maxBytes = detected.maxVarcharBytes();
        return maxBytes > 0 ? JdbcTables.truncateUtf8(entry.errorMessage(), maxBytes) : entry.errorMessage();
    }

    @Override
    public void recordInNewTransaction(ChangelogEntry entry) {
        this.bookkeeping.executeWithoutResult(status -> record(entry));
    }

    @Override
    public void delete(Collection<String> scriptIds) {
        this.bookkeeping.executeWithoutResult(status -> {
            for (String scriptId : scriptIds) {
                this.jdbc.update("DELETE FROM " + this.table + " WHERE SCRIPT_ID = ?", scriptId);
            }
        });
    }

    private record Database(String productName, String url) {
    }
}
