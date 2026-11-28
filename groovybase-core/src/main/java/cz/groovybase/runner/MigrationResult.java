package cz.groovybase.runner;

import java.time.Duration;
import java.util.List;

/**
 * Outcome of one run.
 *
 * @param outcome         success, skipped or failed
 * @param failureKind     why the run failed, {@code null} otherwise
 * @param executedScripts file names of the scripts executed successfully in this run, in order
 * @param failedScript    file name of the script that failed, if a script failed
 * @param message         explanation of a failure or of a skipped run
 * @param error           the underlying exception, if any
 * @param duration        how long the run took
 */
public record MigrationResult(Outcome outcome, FailureKind failureKind, List<String> executedScripts,
        String failedScript, String message, Throwable error, Duration duration) {

    public enum Outcome {

        /** Everything is up to date. */
        SUCCESS,

        /** Nothing was executed because the dependencies were not available; try again on the next start. */
        SKIPPED,

        FAILED
    }

    public boolean isSuccess() {
        return this.outcome == Outcome.SUCCESS;
    }

    public boolean isSkipped() {
        return this.outcome == Outcome.SKIPPED;
    }

    public boolean isFailed() {
        return this.outcome == Outcome.FAILED;
    }
}
