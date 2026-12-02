package cz.groovybase.lock;

/**
 * A held lock. Closing the handle releases it.
 */
public interface LockHandle extends AutoCloseable {

    /**
     * {@code false} once the lock is no longer known to be ours: it was released, another instance took
     * it over, or it could not be renewed in time. The runner checks this before every script and again
     * when the script has finished, before its transaction is committed. A script can check it while it
     * runs, through {@link ScriptLock}.
     */
    boolean isValid();

    /** Releases the lock. Calling it more than once has no effect. */
    @Override
    void close();
}
