package cz.groovybase.lock;

import cz.groovybase.GroovyBaseException;

/**
 * The lock of the run is lost: another instance may be running the scripts by now. Thrown by
 * {@link ScriptLock#ensureHeld()}, for a script to stop with.
 *
 * <p>The runner does not take it for a failure of the script. The run ends as a run that lost its lock,
 * and the script is not recorded.
 */
public class LockLostException extends GroovyBaseException {

    private static final long serialVersionUID = 1L;

    public LockLostException(String message) {
        super(message);
    }
}
