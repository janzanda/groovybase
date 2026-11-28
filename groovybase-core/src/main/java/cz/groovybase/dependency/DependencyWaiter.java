package cz.groovybase.dependency;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import cz.groovybase.GroovyBaseException;

/**
 * Waits until every dependency has been seen available, retrying each one with its own exponential
 * backoff, for at most the given total time.
 *
 * <p>Every dependency is checked at least once, even with a zero timeout. No attempt is started after
 * the timeout has elapsed. A dependency that was available once is not checked again.
 */
public class DependencyWaiter {

    private static final Logger log = LoggerFactory.getLogger(DependencyWaiter.class);

    private final List<DependencyCheck> checks;

    private final Duration timeout;

    private final Timing timing;

    public DependencyWaiter(List<DependencyCheck> checks, Duration timeout) {
        this(checks, timeout, Timing.SYSTEM);
    }

    DependencyWaiter(List<DependencyCheck> checks, Duration timeout, Timing timing) {
        this.checks = List.copyOf(checks);
        this.timeout = timeout;
        this.timing = timing;
    }

    /** Names of the dependencies this waiter checks. */
    public List<String> names() {
        return this.checks.stream().map(DependencyCheck::name).toList();
    }

    /**
     * Blocks until all dependencies are available.
     *
     * @throws DependencyTimeoutException if some are still unavailable when the timeout elapses
     */
    public void await() {
        if (this.checks.isEmpty()) {
            return;
        }
        long started = this.timing.nanoTime();
        long deadline = started + this.timeout.toNanos();
        List<Pending> pending = new ArrayList<>();
        for (DependencyCheck check : this.checks) {
            pending.add(new Pending(check, started));
        }
        log.info("Waiting for {} dependenc{} (timeout {}): {}", pending.size(), pending.size() == 1 ? "y" : "ies",
                this.timeout, names());
        while (true) {
            long now = this.timing.nanoTime();
            for (Iterator<Pending> iterator = pending.iterator(); iterator.hasNext();) {
                Pending candidate = iterator.next();
                if (candidate.nextAttemptAt - now > 0) {
                    continue;
                }
                if (attempt(candidate)) {
                    iterator.remove();
                }
            }
            if (pending.isEmpty()) {
                log.info("All dependencies are available after {} ms",
                        TimeUnit.NANOSECONDS.toMillis(this.timing.nanoTime() - started));
                return;
            }
            now = this.timing.nanoTime();
            if (deadline - now <= 0) {
                String summary = pending.stream().map(p -> "'" + p.check.name() + "' (" + p.lastDetail + ")")
                        .collect(Collectors.joining(", "));
                throw new DependencyTimeoutException("Dependencies not available within " + this.timeout + ": "
                        + summary, pending.stream().map(p -> p.check.name()).toList());
            }
            long wakeAt = deadline;
            for (Pending candidate : pending) {
                if (candidate.nextAttemptAt - wakeAt < 0) {
                    wakeAt = candidate.nextAttemptAt;
                }
            }
            if (wakeAt - now > 0) {
                sleep(wakeAt - now);
            }
        }
    }

    private boolean attempt(Pending candidate) {
        DependencyStatus status;
        try {
            status = candidate.check.check();
            if (status == null) {
                status = DependencyStatus.down("check returned no status");
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new GroovyBaseException("Interrupted while checking dependency '" + candidate.check.name() + "'",
                    ex);
        }
        catch (Exception ex) {
            status = DependencyStatus.down(ex.toString());
        }
        candidate.attempts++;
        if (status.available()) {
            log.info("Dependency '{}' is available ({})", candidate.check.name(), status.detail());
            return true;
        }
        candidate.lastDetail = status.detail();
        Duration delay = candidate.check.retryPolicy().delayAfter(candidate.attempts);
        candidate.nextAttemptAt = this.timing.nanoTime() + delay.toNanos();
        if (candidate.attempts == 1) {
            log.info("Dependency '{}' is not available yet ({}), retrying", candidate.check.name(), status.detail());
        }
        else {
            log.debug("Dependency '{}' is still not available after {} attempts ({}), next attempt in {}",
                    candidate.check.name(), candidate.attempts, status.detail(), delay);
        }
        return false;
    }

    private void sleep(long nanos) {
        try {
            this.timing.sleep(nanos);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new GroovyBaseException("Interrupted while waiting for dependencies", ex);
        }
    }

    private static final class Pending {

        private final DependencyCheck check;

        private long nextAttemptAt;

        private int attempts;

        private String lastDetail = "not checked";

        Pending(DependencyCheck check, long nextAttemptAt) {
            this.check = check;
            this.nextAttemptAt = nextAttemptAt;
        }
    }

    /** Clock and sleep, replaceable in tests. */
    interface Timing {

        Timing SYSTEM = new Timing() {

            @Override
            public long nanoTime() {
                return System.nanoTime();
            }

            @Override
            public void sleep(long nanos) throws InterruptedException {
                TimeUnit.NANOSECONDS.sleep(nanos);
            }
        };

        long nanoTime();

        void sleep(long nanos) throws InterruptedException;
    }
}
