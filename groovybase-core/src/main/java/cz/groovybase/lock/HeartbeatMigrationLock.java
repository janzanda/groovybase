package cz.groovybase.lock;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import cz.groovybase.GroovyBaseException;

/**
 * A lock that is one record with an owner and an expiration time, wherever that record is stored.
 *
 * <p>This class holds what does not depend on the storage: waiting for the lock, the heartbeat that
 * keeps pushing the expiration forward while the lock is held, and noticing that the lock was lost. A
 * subclass provides four operations on its record. Each of them must be atomic and must use the clock
 * of the store, not of this instance, so that instances with different clocks agree on when a lock has
 * expired.
 */
public abstract class HeartbeatMigrationLock implements MigrationLock {

    /** Default time after which a lock that is not renewed may be taken over. */
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(60);

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final String name;

    private final String owner;

    private final Duration ttl;

    private final Duration heartbeatInterval;

    private final Duration pollInterval;

    /**
     * @param name              what the lock is called in messages (the table or collection)
     * @param owner             identification of this instance
     * @param ttl               time after which a lock that is not renewed may be taken over
     * @param heartbeatInterval how often a held lock is renewed
     * @param pollInterval      how often a waiting instance tries again
     */
    protected HeartbeatMigrationLock(String name, String owner, Duration ttl, Duration heartbeatInterval,
            Duration pollInterval) {
        if (ttl.toMillis() <= 0 || heartbeatInterval.toMillis() <= 0 || pollInterval.toMillis() <= 0) {
            throw new IllegalArgumentException("Lock ttl, heartbeat interval and poll interval must be positive");
        }
        this.name = name;
        this.owner = owner;
        this.ttl = ttl;
        this.heartbeatInterval = heartbeatInterval;
        this.pollInterval = pollInterval;
    }

    /** The heartbeat interval used unless one is given: three renewals per time-to-live. */
    protected static Duration defaultHeartbeatInterval(Duration ttl) {
        return ttl.dividedBy(3);
    }

    /** The poll interval used unless one is given: once per second, more often for a short time-to-live. */
    protected static Duration defaultPollInterval(Duration ttl) {
        Duration third = ttl.dividedBy(3);
        return Duration.ofSeconds(1).compareTo(third) <= 0 ? Duration.ofSeconds(1) : third;
    }

    /** Identification of this instance. */
    protected final String owner() {
        return this.owner;
    }

    /** Time after which a lock that is not renewed may be taken over. */
    protected final Duration ttl() {
        return this.ttl;
    }

    /** Creates the record of the lock if it does not exist yet. Called before every attempt to acquire it. */
    protected abstract void prepare();

    /**
     * Takes the lock if it is free or expired, in one atomic step.
     *
     * @return the outcome, see {@link Attempt}
     */
    protected abstract Attempt tryAcquire();

    /**
     * Pushes the expiration of the lock forward if this instance still owns it.
     *
     * @return {@code false} if the lock belongs to somebody else by now
     */
    protected abstract boolean renew();

    /** Frees the lock if this instance still owns it. */
    protected abstract void release();

    @Override
    public LockHandle acquire(Duration waitTimeout) {
        prepare();
        long deadline = System.nanoTime() + waitTimeout.toNanos();
        boolean announced = false;
        while (true) {
            long attemptStarted = System.nanoTime();
            Attempt attempt = tryAcquire();
            if (attempt.acquired()) {
                if (attempt.previousOwner() != null) {
                    this.log.warn("Took over lock {} from '{}', whose lock expired without being released", this.name,
                            attempt.previousOwner());
                }
                this.log.debug("Acquired lock {} as '{}'", this.name, this.owner);
                return new Handle(attemptStarted);
            }
            if (!announced) {
                this.log.info("Lock {} is held by '{}', waiting up to {} for it", this.name, attempt.previousOwner(),
                        waitTimeout);
                announced = true;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new LockTimeoutException("Could not acquire lock " + this.name + " within " + waitTimeout
                        + ": held by '" + attempt.previousOwner() + "' since " + attempt.lockedAt());
            }
            sleep(Math.min(remaining, this.pollInterval.toNanos()));
        }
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

    /**
     * Outcome of one attempt to take the lock.
     *
     * @param acquired      whether the lock is ours now
     * @param previousOwner on success the owner whose expired lock was taken over (or {@code null}),
     *                      on failure the current holder
     * @param lockedAt      on failure the time the current holder took the lock
     */
    public record Attempt(boolean acquired, String previousOwner, Instant lockedAt) {
    }

    private final class Handle implements LockHandle {

        private final ScheduledExecutorService heartbeat;

        private final AtomicBoolean released = new AtomicBoolean();

        private volatile boolean lost;

        /** Local monotonic time until which the record is known to carry our owner and a future expiration. */
        private volatile long confirmedUntil;

        Handle(long acquiredAt) {
            this.confirmedUntil = acquiredAt + HeartbeatMigrationLock.this.ttl.toNanos();
            // What the heartbeat logs carries the logging context of the thread that took the lock, which
            // says, for one, which target the lock belongs to.
            Map<String, String> loggingContext = MDC.getCopyOfContextMap();
            this.heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(() -> {
                    if (loggingContext != null) {
                        MDC.setContextMap(loggingContext);
                    }
                    runnable.run();
                }, "groovybase-lock-heartbeat");
                thread.setDaemon(true);
                return thread;
            });
            long interval = HeartbeatMigrationLock.this.heartbeatInterval.toNanos();
            this.heartbeat.scheduleWithFixedDelay(this::beat, interval, interval, TimeUnit.NANOSECONDS);
        }

        private void beat() {
            if (this.released.get() || this.lost) {
                return;
            }
            long started = System.nanoTime();
            try {
                if (renew()) {
                    this.confirmedUntil = started + HeartbeatMigrationLock.this.ttl.toNanos();
                }
                else if (!this.released.get()) {
                    this.lost = true;
                    HeartbeatMigrationLock.this.log.error("Lock {} is no longer held by '{}': it expired and was taken"
                            + " over by another instance. No further scripts will be started here.",
                            HeartbeatMigrationLock.this.name, HeartbeatMigrationLock.this.owner);
                }
            }
            catch (RuntimeException ex) {
                if (!this.released.get()) {
                    HeartbeatMigrationLock.this.log.warn("Could not renew lock {}: {}", HeartbeatMigrationLock.this.name,
                            ex.toString());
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
                HeartbeatMigrationLock.this.log.debug("Released lock {}", HeartbeatMigrationLock.this.name);
            }
            catch (RuntimeException ex) {
                HeartbeatMigrationLock.this.log.warn("Could not release lock {}; it will expire in at most {}: {}",
                        HeartbeatMigrationLock.this.name, HeartbeatMigrationLock.this.ttl, ex.toString());
            }
        }
    }
}
