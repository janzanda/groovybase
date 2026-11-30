package cz.groovybase.runner;

import cz.groovybase.GroovyBaseException;

/**
 * A script that is executed once was modified after it had been executed.
 */
public class ChecksumMismatchException extends GroovyBaseException {

    private static final long serialVersionUID = 1L;

    public ChecksumMismatchException(String message) {
        super(message);
    }
}
