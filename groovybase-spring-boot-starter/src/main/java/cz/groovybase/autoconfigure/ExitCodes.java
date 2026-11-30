package cz.groovybase.autoconfigure;

import cz.groovybase.runner.MigrationResult;

/**
 * Process exit codes used in mode {@code run-once} and by {@code fail-action=exit}.
 */
public final class ExitCodes {

    /** The run succeeded, or was skipped because {@code dependencies-on-timeout=skip}. */
    public static final int OK = 0;

    /** A script failed. */
    public static final int SCRIPT_FAILED = 1;

    /** A script that is executed once was modified after its execution. */
    public static final int VALIDATION_FAILED = 2;

    /** Dependencies did not become available in time. */
    public static final int DEPENDENCY_TIMEOUT = 3;

    /** The lock was held by another instance for the whole waiting time. */
    public static final int LOCK_TIMEOUT = 4;

    /** The lock was lost while scripts were running. */
    public static final int LOCK_LOST = 5;

    /** Any other error, for example the database being unreachable. */
    public static final int ERROR = 6;

    private ExitCodes() {
    }

    public static int of(MigrationResult result) {
        if (!result.isFailed()) {
            return OK;
        }
        return switch (result.failureKind()) {
            case SCRIPT -> SCRIPT_FAILED;
            case VALIDATION -> VALIDATION_FAILED;
            case DEPENDENCY_TIMEOUT -> DEPENDENCY_TIMEOUT;
            case LOCK_TIMEOUT -> LOCK_TIMEOUT;
            case LOCK_LOST -> LOCK_LOST;
            case ERROR -> ERROR;
        };
    }
}
