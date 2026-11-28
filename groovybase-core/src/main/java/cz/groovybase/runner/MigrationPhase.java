package cz.groovybase.runner;

/**
 * Where a run currently is.
 */
public enum MigrationPhase {

    /** No run has started yet in this instance. */
    PENDING,

    WAITING_FOR_DEPENDENCIES,

    WAITING_FOR_LOCK,

    /** Scripts are being executed. */
    RUNNING,

    /** The last run finished and everything is up to date. */
    SUCCEEDED,

    /** The last run executed nothing because the dependencies were not available. */
    SKIPPED,

    /** The last run failed. */
    FAILED;

    /** Whether a run is in progress. */
    public boolean isActive() {
        return this == WAITING_FOR_DEPENDENCIES || this == WAITING_FOR_LOCK || this == RUNNING;
    }

    /** Whether a run has finished, whatever its outcome. */
    public boolean isFinished() {
        return this == SUCCEEDED || this == SKIPPED || this == FAILED;
    }
}
