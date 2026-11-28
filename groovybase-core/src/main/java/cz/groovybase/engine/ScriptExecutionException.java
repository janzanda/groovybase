package cz.groovybase.engine;

import cz.groovybase.GroovyBaseException;

/**
 * A script could not be compiled or threw a checked exception.
 */
public class ScriptExecutionException extends GroovyBaseException {

    private static final long serialVersionUID = 1L;

    public ScriptExecutionException(String message, Throwable cause) {
        super(message, cause);
    }
}
