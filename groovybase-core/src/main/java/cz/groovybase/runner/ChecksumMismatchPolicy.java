package cz.groovybase.runner;

/**
 * What to do when a versioned script that was already executed successfully has changed since.
 */
public enum ChecksumMismatchPolicy {

    /** Treat it as an error; nothing is executed. */
    FAIL,

    /** Log a warning and carry on. The changed script is not executed again. */
    WARN
}
