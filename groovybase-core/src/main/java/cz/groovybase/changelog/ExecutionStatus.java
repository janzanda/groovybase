package cz.groovybase.changelog;

/**
 * Outcome of the last execution of a script.
 */
public enum ExecutionStatus {

    SUCCESS,

    /** The script threw an exception. It is executed again on the next run. */
    FAILED
}
