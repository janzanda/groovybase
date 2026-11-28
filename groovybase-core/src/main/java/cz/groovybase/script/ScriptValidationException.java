package cz.groovybase.script;

import cz.groovybase.GroovyBaseException;

/**
 * The set of scripts is invalid: bad file name, duplicate version, unknown directive, unreadable resource.
 * Raised while the scripts are being loaded, i.e. at application startup.
 */
public class ScriptValidationException extends GroovyBaseException {

    private static final long serialVersionUID = 1L;

    public ScriptValidationException(String message) {
        super(message);
    }

    public ScriptValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
