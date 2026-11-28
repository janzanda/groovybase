package cz.groovybase;

/**
 * Base class of all exceptions thrown by groovybase.
 */
public class GroovyBaseException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public GroovyBaseException(String message) {
        super(message);
    }

    public GroovyBaseException(String message, Throwable cause) {
        super(message, cause);
    }
}
