package cz.groovybase.lock;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;

import cz.groovybase.GroovyBaseException;
import cz.groovybase.jdbc.JdbcTables;

/**
 * Lock kept in a single database row.
 *
 * <p>The row stores the owner and an expiration time. Taking the lock is one atomic {@code UPDATE} that
 * succeeds only if the row is free or expired. While the lock is held, a heartbeat thread keeps pushing
 * the expiration forward, so a lock is only ever taken over when its owner died (or lost the database)
 * without releasing it. Expiration is computed from the database clock, not from the clocks of the
 * instances.
 */
public class JdbcMigrationLock implements MigrationLock {

    /** Default table name. */
    public static final String DEFAULT_TABLE = "GB_LOCK";

    /** Default time after which a lock that is not renewed may be taken over. */
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(60);

    private static final Logger log = LoggerFactory.getLogger(JdbcMigrationLock.class);

    private final JdbcOperations jdbc;

    private final TransactionOperations bookkeeping;

    private final String table;

    private final String owner;

    private final Duration ttl;

    private final Duration heartbeatInterval;

    private final Duration pollInterval;

    private final AtomicBoolean tableEnsured = new AtomicBoolean();

    /**
     * Creates a lock renewed three times per time-to-live and polled once per second while waiting.
     */
    public JdbcMigrationLock(DataSource dataSource, String table, String owner, Duration ttl) {
        this(dataSource, table, owner, ttl, ttl.dividedBy(3), min(Duration.ofSeconds(1), ttl.dividedBy(3)));
    }

    public JdbcMigrationLock(DataSource dataSource, String table, String owner, Duration ttl,
            Duration heartbeatInterval, Duration pollInterval) {
        this(new JdbcTemplate(dataSource), JdbcTables.newBookkeepingTransactions(dataSource), table, owner, ttl,
                heartbeatInterval, pollInterval);
    }

    public JdbcMigrationLock(JdbcOperations jdbc, TransactionOperations bookkeeping, String table, String owner,
            Duration ttl, Duration heartbeatInterval, Duration pollInterval) {
        if (ttl.toMillis() <= 0 || heartbeatInterval.toMillis() <= 0 || pollInterval.toMillis() <= 0) {
            throw new IllegalArgumentException("Lock ttl, heartbeat interval and poll interval must be positive");
        }
        this.jdbc = jdbc;
        this.bookkeeping = bookkeeping;
        this.table = JdbcTables.requireValidName(table);
        this.owner = owner;
        this.ttl = ttl;
        this.heartbeatInterval = heartbeatInterval;
        this.pollInterval = pollInterval;
    }

    @Override
    public LockHandle acquire(Duration waitTimeout) {
        ensureTable();
        long deadline = System.nanoTime() + waitTimeout.toNanos();
        boolean announced = false;
        while (true) {
            long attemptStarted = System.nanoTime();
            Attempt attempt = tryAcquire();
            if (attempt.acquired()) {
                if (attempt.previousOwner() != null) {
                    log.warn("Took over lock {} from '{}', whose lock expired without being released", this.table,
                            attempt.previousOwner());
                }
                log.debug("Acquired lock {} as '{}'", this.table, this.owner);
                return new Handle(attemptStarted);
            }
            if (!announced) {
                log.info("Lock {} is held by '{}', waiting up to {} for it", this.table, attempt.previousOwner(),
                        waitTimeout);
                announced = true;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new LockTimeoutException("Could not acquire lock " + this.table + " within " + waitTimeout
                        + ": held by '" + attempt.previousOwner() + "' since " + attempt.lockedAt());
            }
            sleep(Math.min(remaining, this.pollInterval.toNanos()));
        }
    }

    /** Creates the lock table and its single row if they do not exist yet. */
    public void ensureTable() {
        if (this.tableEnsured.get()) {
            return;
        }
        JdbcTables.ensureExists(this.jdbc, this.bookkeeping, this.table, "CREATE TABLE " + this.table + " ("
                + "ID INTEGER NOT NULL, "
                + "LOCKED_BY VARCHAR(255), "
                + "LOCKED_AT BIGINT, "
                + "EXPIRES_AT BIGINT, "
                + "CONSTRAINT PK_" + JdbcTables.simpleName(this.table) + " PRIMARY KEY (ID))");
        if (!rowExists()) {
            try {
                this.bookkeeping.executeWithoutResult(
                        status -> this.jdbc.update("INSERT INTO " + this.table + " (ID) VALUES (1)"));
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

    private Attempt tryAcquire() {
        return this.bookkeeping.execute(status -> {
            long now = databaseTime();
            Row before = readRow();
            int updated = this.jdbc.update("UPDATE " + this.table + " SET LOCKED_BY = ?, LOCKED_AT = ?,"
                    + " EXPIRES_AT = ? WHERE ID = 1 AND (LOCKED_BY IS NULL OR EXPIRES_AT < ?)", this.owner, now,
                    now + this.ttl.toMillis(), now);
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
                (rs, index) -> new Row(rs.getString(1), rs.getObject(2, Long.class)));
        return rows.isEmpty() ? new Row(null, null) : rows.get(0);
    }

    private boolean renew() {
        Integer updated = this.bookkeeping.execute(status -> {
            long now = databaseTime();
            return this.jdbc.update("UPDATE " + this.table + " SET EXPIRES_AT = ? WHERE ID = 1 AND LOCKED_BY = ?",
                    now + this.ttl.toMillis(), this.owner);
        });
        return updated != null && updated == 1;
    }

    private void release() {
        this.bookkeeping.executeWithoutResult(status -> this.jdbc.update("UPDATE " + this.table
                + " SET LOCKED_BY = NULL, LOCKED_AT = NULL, EXPIRES_AT = NULL WHERE ID = 1 AND LOCKED_BY = ?",
                this.owner));
    }

    /** Current time of the database in epoch milliseconds. */
    private long databaseTime() {
        Timestamp now = this.jdbc.queryForObject("SELECT CURRENT_TIMESTAMP FROM " + this.table + " WHERE ID = 1",
                Timestamp.class);
        if (now == null) {
            throw new GroovyBaseException("Lock table " + this.table + " has no row with ID 1");
        }
        return now.getTime();
    }

    private static void sleep(long nanos) {
        try {
            TimeUnit.NANOSECONDS.sleep(nanos);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new GroovyBaseException("Interrupted while waiting for the lock", ex);
        }
    }

    private static Duration min(Duration left, Duration right) {
        return left.compareTo(right) <= 0 ? left : right;
    }

    /**
     * @param acquired      whether the lock is ours now
     * @param previousOwner on success the owner whose expired lock was taken over (or {@code null}),
     *                      on failure the current holder
     * @param lockedAt      on failure the time the current holder took the lock
     */
    private record Attempt(boolean acquired, String previousOwner, Instant lockedAt) {
    }

    private record Row(String lockedBy, Long lockedAt) {
    }

    private final class Handle implements LockHandle {

        private final ScheduledExecutorService heartbeat;

        private final AtomicBoolean released = new AtomicBoolean();

        private volatile boolean lost;

        /** Local monotonic time until which the row is known to carry our owner and a future expiration. */
        private volatile long confirmedUntil;

        Handle(long acquiredAt) {
            this.confirmedUntil = acquiredAt + JdbcMigrationLock.this.ttl.toNanos();
            this.heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "groovybase-lock-heartbeat");
                thread.setDaemon(true);
                return thread;
            });
            long interval = JdbcMigrationLock.this.heartbeatInterval.toNanos();
            this.heartbeat.scheduleWithFixedDelay(this::beat, interval, interval, TimeUnit.NANOSECONDS);
        }

        private void beat() {
            if (this.released.get() || this.lost) {
                return;
            }
            long started = System.nanoTime();
            try {
                if (renew()) {
                    this.confirmedUntil = started + JdbcMigrationLock.this.ttl.toNanos();
                }
                else if (!this.released.get()) {
                    this.lost = true;
                    log.error("Lock {} is no longer held by '{}': it expired and was taken over by another"
                            + " instance. No further scripts will be started here.", JdbcMigrationLock.this.table,
                            JdbcMigrationLock.this.owner);
                }
            }
            catch (RuntimeException ex) {
                if (!this.released.get()) {
                    log.warn("Could not renew lock {}: {}", JdbcMigrationLock.this.table, ex.toString());
                }
            }
        }

        @Override
        public boolean isValid() {
            return !this.released.get() && !this.lost && System.nanoTime() - this.confirmedUntil < 0;
        }

        @Override
        public void close() {
            if (!this.released.compareAndSet(false, true)) {
                return;
            }
            this.heartbeat.shutdownNow();
            try {
                release();
                log.debug("Released lock {}", JdbcMigrationLock.this.table);
            }
            catch (RuntimeException ex) {
                log.warn("Could not release lock {}; it will expire in at most {}: {}", JdbcMigrationLock.this.table,
                        JdbcMigrationLock.this.ttl, ex.toString());
            }
        }
    }
}
