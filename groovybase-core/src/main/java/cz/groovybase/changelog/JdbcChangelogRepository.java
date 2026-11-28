package cz.groovybase.changelog;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

import cz.groovybase.jdbc.JdbcTables;
import cz.groovybase.script.ScriptType;

/**
 * Changelog stored in a single table, using only portable SQL and column types.
 */
public class JdbcChangelogRepository implements ChangelogRepository {

    /** Default table name. */
    public static final String DEFAULT_TABLE = "GB_CHANGELOG";

    private static final String COLUMNS = "SCRIPT_ID, SCRIPT_TYPE, SCRIPT_VERSION, DESCRIPTION, FILE_NAME, CHECKSUM,"
            + " STATUS, EXECUTED_AT, DURATION_MS, ERROR_MESSAGE, EXECUTED_BY, EXEC_COUNT";

    private final JdbcOperations jdbc;

    private final TransactionOperations bookkeeping;

    private final String table;

    public JdbcChangelogRepository(DataSource dataSource, String table) {
        this(new JdbcTemplate(dataSource), JdbcTables.newBookkeepingTransactions(dataSource), table);
    }

    public JdbcChangelogRepository(JdbcOperations jdbc, TransactionOperations bookkeeping, String table) {
        this.jdbc = jdbc;
        this.bookkeeping = bookkeeping;
        this.table = JdbcTables.requireValidName(table);
    }

    @Override
    public void ensureTable() {
        JdbcTables.ensureExists(this.jdbc, this.bookkeeping, this.table, "CREATE TABLE " + this.table + " ("
                + "SCRIPT_ID VARCHAR(200) NOT NULL, "
                + "SCRIPT_TYPE VARCHAR(10) NOT NULL, "
                + "SCRIPT_VERSION VARCHAR(50), "
                + "DESCRIPTION VARCHAR(200) NOT NULL, "
                + "FILE_NAME VARCHAR(255) NOT NULL, "
                + "CHECKSUM VARCHAR(64) NOT NULL, "
                + "STATUS VARCHAR(10) NOT NULL, "
                + "EXECUTED_AT TIMESTAMP NOT NULL, "
                + "DURATION_MS BIGINT NOT NULL, "
                + "ERROR_MESSAGE VARCHAR(" + ChangelogEntry.MAX_ERROR_LENGTH + "), "
                + "EXECUTED_BY VARCHAR(255) NOT NULL, "
                + "EXEC_COUNT INTEGER NOT NULL, "
                + "CONSTRAINT PK_" + JdbcTables.simpleName(this.table) + " PRIMARY KEY (SCRIPT_ID))");
    }

    @Override
    public Map<String, ChangelogEntry> findAll() {
        return this.bookkeeping.execute(status -> {
            Map<String, ChangelogEntry> entries = new LinkedHashMap<>();
            this.jdbc.query("SELECT " + COLUMNS + " FROM " + this.table, rs -> {
                String error = rs.getString("ERROR_MESSAGE");
                ChangelogEntry entry = new ChangelogEntry(rs.getString("SCRIPT_ID"),
                        ScriptType.valueOf(rs.getString("SCRIPT_TYPE")), rs.getString("SCRIPT_VERSION"),
                        rs.getString("DESCRIPTION"), rs.getString("FILE_NAME"), rs.getString("CHECKSUM"),
                        ExecutionStatus.valueOf(rs.getString("STATUS")), rs.getTimestamp("EXECUTED_AT").toInstant(),
                        rs.getLong("DURATION_MS"), error, rs.getString("EXECUTED_BY"), rs.getInt("EXEC_COUNT"));
                entries.put(entry.scriptId(), entry);
            });
            return entries;
        });
    }

    @Override
    public void record(ChangelogEntry entry) {
        Object[] values = { entry.type().name(), entry.version(), entry.description(), entry.fileName(),
                entry.checksum(), entry.status().name(), Timestamp.from(entry.executedAt()), entry.durationMs(),
                entry.errorMessage(), entry.executedBy(), entry.scriptId() };
        int[] types = { Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR,
                Types.TIMESTAMP, Types.BIGINT, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR };
        int updated = this.jdbc.update("UPDATE " + this.table + " SET SCRIPT_TYPE = ?, SCRIPT_VERSION = ?,"
                + " DESCRIPTION = ?, FILE_NAME = ?, CHECKSUM = ?, STATUS = ?, EXECUTED_AT = ?, DURATION_MS = ?,"
                + " ERROR_MESSAGE = ?, EXECUTED_BY = ?, EXEC_COUNT = EXEC_COUNT + 1 WHERE SCRIPT_ID = ?", values,
                types);
        if (updated == 0) {
            this.jdbc.update("INSERT INTO " + this.table + " (SCRIPT_TYPE, SCRIPT_VERSION, DESCRIPTION, FILE_NAME,"
                    + " CHECKSUM, STATUS, EXECUTED_AT, DURATION_MS, ERROR_MESSAGE, EXECUTED_BY, SCRIPT_ID,"
                    + " EXEC_COUNT) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)", values, types);
        }
    }

    @Override
    public void recordInNewTransaction(ChangelogEntry entry) {
        this.bookkeeping.executeWithoutResult(status -> record(entry));
    }
}
