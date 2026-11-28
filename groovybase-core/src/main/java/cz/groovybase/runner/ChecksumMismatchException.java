package cz.groovybase.runner;

import cz.groovybase.GroovyBaseException;

/**
 * An already executed versioned script was modified.
 */
public class ChecksumMismatchException extends GroovyBaseException {

    private static final long serialVersionUID = 1L;

    public ChecksumMismatchException(String message) {
        super(message);
    }
}
