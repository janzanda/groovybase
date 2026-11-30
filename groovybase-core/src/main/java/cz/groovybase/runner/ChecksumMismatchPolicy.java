package cz.groovybase.runner;

/**
 * What to do when a script that is executed once has changed since it was executed successfully.
 */
public enum ChecksumMismatchPolicy {

    /** Treat it as an error; nothing is executed. */
    FAIL,

    /** Log a warning and carry on. The changed script is not executed again. */
    WARN
}
