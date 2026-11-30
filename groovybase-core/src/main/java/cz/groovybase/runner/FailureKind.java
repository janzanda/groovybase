package cz.groovybase.runner;

/**
 * Why a run failed.
 */
public enum FailureKind {

    /** A script threw an exception. */
    SCRIPT,

    /** A script that is executed once was modified after it had been executed. */
    VALIDATION,

    /** Dependencies did not become available in time. */
    DEPENDENCY_TIMEOUT,

    /** Another instance held the lock for the whole waiting time. */
    LOCK_TIMEOUT,

    /** The lock was lost while scripts were running. */
    LOCK_LOST,

    /** Anything else, for example the database being unreachable. */
    ERROR
}
