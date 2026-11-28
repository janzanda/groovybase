package cz.groovybase.lock;

import java.time.Duration;

/**
 * Cluster-wide mutual exclusion: scripts run in one instance at a time.
 */
public interface MigrationLock {

    /**
     * Waits until the lock is free and takes it.
     *
     * @param waitTimeout how long to wait for another instance to release the lock
     * @throws LockTimeoutException if the lock is still held when the timeout elapses
     */
    LockHandle acquire(Duration waitTimeout);
}
