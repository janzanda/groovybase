package cz.groovybase.runner;

/**
 * What to do when the dependencies do not become available in time.
 */
public enum DependencyTimeoutAction {

    /** The run fails. */
    FAIL,

    /** No script is executed in this run; the scripts are tried again on the next start. */
    SKIP
}
