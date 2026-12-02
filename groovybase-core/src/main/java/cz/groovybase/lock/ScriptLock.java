package cz.groovybase.lock;

/**
 * What a script sees of the lock its run holds, as the variable {@code lock}. A script cannot take or
 * release the lock; it can ask whether the run still has it.
 *
 * <p>The runner asks that itself around every script, and takes back the transaction it ran the script
 * in. A script that runs without such a transaction and commits its work in steps is the one that
 * needs to ask: the runner cannot stop it and cannot take anything back, so without asking it would
 * carry on to its end while another instance may be doing the same work.
 */
public interface ScriptLock {

    /** Name of the variable. */
    String VARIABLE = "lock";

    /**
     * {@code false} once the lock is no longer known to belong to this run, see
     * {@link LockHandle#isValid()}.
     */
    boolean isValid();

    /**
     * Returns while the lock is held and throws once it is lost. Called by a script between its steps,
     * or as the last statement of a transaction of its own, which is then rolled back.
     *
     * <p>A script that wants to stop has to let this exception out. If it returns instead, it has
     * finished as far as the runner can tell, and is recorded as executed.
     *
     * @throws LockLostException if the lock is lost
     */
    void ensureHeld();
}
