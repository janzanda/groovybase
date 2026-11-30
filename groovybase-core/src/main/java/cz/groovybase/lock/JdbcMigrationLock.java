package cz.groovybase.lock;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;

import cz.groovybase.GroovyBaseException;
import cz.groovybase.jdbc.DatabasePlatform;
import cz.groovybase.jdbc.JdbcSchema;
import cz.groovybase.jdbc.JdbcTables;

/**
 * Lock kept in a single database row.
 *
 * <p>The row stores the owner and an expiration time. Taking the lock is one atomic {@code UPDATE} that
 * succeeds only if the row is free or expired. While the lock is held, a heartbeat thread keeps pushing
 * the expiration forward, so a lock is only ever taken over when its owner died (or lost the database)
 * without releasing it. Expiration is computed from the database clock, not from the clocks of the
 * instances. Where the database has a function for the current time in epoch milliseconds
 * ({@link DatabasePlatform#currentTimeMillisQuery()}), that one is used; otherwise
 * {@code CURRENT_TIMESTAMP} is read through JDBC.
 */
public class JdbcMigrationLock extends HeartbeatMigrationLock {

    /** Default table name. */
    public static final String DEFAULT_TABLE = JdbcSchema.DEFAULT_LOCK_TABLE;

    private final JdbcOperations jdbc;

    private final TransactionOperations bookkeeping;

    private final String table;

    private final AtomicBoolean tableEnsured = new AtomicBoolean();

    private volatile DatabasePlatform platform;

    /**
     * Creates a lock renewed three times per time-to-live and polled once per second while waiting.
     */
    public JdbcMigrationLock(DataSource dataSource, String table, String owner, Duration ttl) {
        this(dataSource, table, owner, ttl, defaultHeartbeatInterval(ttl), defaultPollInterval(ttl));
    }

    public JdbcMigrationLock(DataSource dataSource, String table, String owner, Duration ttl,
            Duration heartbeatInterval, Duration pollInterval) {
        this(new JdbcTemplate(dataSource), JdbcTables.newBookkeepingTransactions(dataSource), table, owner, ttl,
                heartbeatInterval, pollInterval);
    }

    public JdbcMigrationLock(JdbcOperations jdbc, TransactionOperations bookkeeping, String table, String owner,
            Duration ttl, Duration heartbeatInterval, Duration pollInterval) {
        super(JdbcTables.requireValidName(table), owner, ttl, heartbeatInterval, pollInterval);
        this.jdbc = jdbc;
        this.bookkeeping = bookkeeping;
        this.table = table;
    }

    @Override
    protected void prepare() {
        ensureTable();
    }

    /** Creates the lock table and its single row if they do not exist yet. */
    public void ensureTable() {
        if (this.tableEnsured.get()) {
            return;
        }
        JdbcTables.ensureExists(this.jdbc, this.bookkeeping, this.table,
                () -> JdbcSchema.lockTable(platform(), this.table));
        if (!rowExists()) {
            try {
                this.bookkeeping.executeWithoutResult(
                        status -> this.jdbc.update(JdbcSchema.lockRow(this.table)));
            }
            catch (DataAccessException | TransactionException ex) {
                if (!rowExists()) {
                    throw new GroovyBaseException("Cannot initialize lock table " + this.table, ex);
                }
            }
        }
        this.tableEnsured.set(true);
    }

    private boolean rowExists() {
        Integer count = this.bookkeeping.execute(status -> this.jdbc
                .queryForObject("SELECT COUNT(*) FROM " + this.table + " WHERE ID = 1", Integer.class));
        return count != null && count > 0;
    }

    @Override
    protected Attempt tryAcquire() {
        // Who holds the row is only needed for messages, so it is read in a transaction of its own.
        // MariaDB 11.8 rejects the UPDATE below ("Record has changed since last read") if the row has
        // changed since the same transaction read it, instead of evaluating the condition again.
        Row before = this.bookkeeping.execute(status -> readRow());
        return this.bookkeeping.execute(status -> {
            long now = databaseTime();
            int updated = this.jdbc.update("UPDATE " + this.table + " SET LOCKED_BY = ?, LOCKED_AT = ?,"
                    + " EXPIRES_AT = ? WHERE ID = 1 AND (LOCKED_BY IS NULL OR EXPIRES_AT < ?)", owner(), now,
                    now + ttl().toMillis(), now);
            if (updated == 1) {
                return new Attempt(true, before.lockedBy(), null);
            }
            // Read again: the row may have been taken between the first read and the update.
            Row holder = readRow();
            return new Attempt(false, holder.lockedBy() != null ? holder.lockedBy() : "another instance",
                    holder.lockedAt() != null ? Instant.ofEpochMilli(holder.lockedAt()) : null);
        });
    }

    private Row readRow() {
        List<Row> rows = this.jdbc.query("SELECT LOCKED_BY, LOCKED_AT FROM " + this.table + " WHERE ID = 1",
                (rs, index) -> {
                    String lockedBy = rs.getString(1);
                    long lockedAt = rs.getLong(2);
                    return new Row(lockedBy, rs.wasNull() ? null : lockedAt);
                });
        return rows.isEmpty() ? new Row(null, null) : rows.get(0);
    }

    @Override
    protected boolean renew() {
        Integer updated = this.bookkeeping.execute(status -> {
            long now = databaseTime();
            return this.jdbc.update("UPDATE " + this.table + " SET EXPIRES_AT = ? WHERE ID = 1 AND LOCKED_BY = ?",
                    now + ttl().toMillis(), owner());
        });
        return updated != null && updated == 1;
    }

    @Override
    protected void release() {
        this.bookkeeping.executeWithoutResult(status -> this.jdbc.update("UPDATE " + this.table
                + " SET LOCKED_BY = NULL, LOCKED_AT = NULL, EXPIRES_AT = NULL WHERE ID = 1 AND LOCKED_BY = ?",
                owner()));
    }

    /** Current time of the database in epoch milliseconds. */
    private long databaseTime() {
        String query = platform().currentTimeMillisQuery();
        if (query != null) {
            Long millis = this.jdbc.queryForObject(query, Long.class);
            if (millis == null) {
                throw new GroovyBaseException("The database did not report its current time (" + query + ")");
            }
            return millis;
        }
        Timestamp now = this.jdbc.queryForObject("SELECT CURRENT_TIMESTAMP FROM " + this.table + " WHERE ID = 1",
                Timestamp.class);
        if (now == null) {
            throw new GroovyBaseException("Lock table " + this.table + " has no row with ID 1");
        }
        return now.getTime();
    }

    /** The database behind the lock, looked up once. */
    private DatabasePlatform platform() {
        DatabasePlatform detected = this.platform;
        if (detected == null) {
            detected = DatabasePlatform.detect(this.jdbc);
            this.platform = detected;
        }
        return detected;
    }

    private record Row(String lockedBy, Long lockedAt) {
    }
}
