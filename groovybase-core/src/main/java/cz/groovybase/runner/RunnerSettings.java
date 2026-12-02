package cz.groovybase.runner;

import java.net.InetAddress;
import java.time.Duration;
import java.util.UUID;

/**
 * Behaviour of the runner.
 *
 * @param lockTimeout             how long to wait for the lock held by another instance
 * @param checksumMismatch        handling of a script that is executed once and was modified afterwards
 * @param transactional           whether scripts run in a transaction unless they say otherwise. This is
 *                                what the configuration asks for; whether there is a transaction manager
 *                                to run a script in is decided by the runner, when it runs
 * @param dependencyTimeoutAction what to do when dependencies do not become available
 * @param instanceId              identification of this instance, recorded with every execution
 * @param orphanedEntries         what to do with changelog entries that have no script any more
 */
public record RunnerSettings(Duration lockTimeout, ChecksumMismatchPolicy checksumMismatch, boolean transactional,
        DependencyTimeoutAction dependencyTimeoutAction, String instanceId, OrphanedEntriesAction orphanedEntries) {

    /** Default time to wait for the lock. */
    public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofMinutes(5);

    /** Settings that keep changelog entries without a script, which is the default. */
    public RunnerSettings(Duration lockTimeout, ChecksumMismatchPolicy checksumMismatch, boolean transactional,
            DependencyTimeoutAction dependencyTimeoutAction, String instanceId) {
        this(lockTimeout, checksumMismatch, transactional, dependencyTimeoutAction, instanceId,
                OrphanedEntriesAction.KEEP);
    }

    public static RunnerSettings defaults() {
        return new RunnerSettings(DEFAULT_LOCK_TIMEOUT, ChecksumMismatchPolicy.FAIL, true,
                DependencyTimeoutAction.FAIL, newInstanceId());
    }

    /**
     * Host name plus a random suffix, so that two instances on one host (or restarts of one instance)
     * are distinguishable.
     */
    public static String newInstanceId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        }
        catch (Exception ex) {
            host = "unknown-host";
        }
        return host + "/" + UUID.randomUUID().toString().substring(0, 8);
    }
}
