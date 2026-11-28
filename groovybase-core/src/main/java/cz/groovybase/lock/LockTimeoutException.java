package cz.groovybase.lock;

import cz.groovybase.GroovyBaseException;

/**
 * The lock was held by another instance for the whole waiting time.
 */
public class LockTimeoutException extends GroovyBaseException {

    private static final long serialVersionUID = 1L;

    public LockTimeoutException(String message) {
        super(message);
    }
}
