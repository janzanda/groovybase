package cz.groovybase.runner;

import java.time.Duration;
import java.util.List;

/**
 * Outcome of one run.
 *
 * <p>For a run over several targets ({@link cz.groovybase.targets.MigrationTargetProvider}) this is the
 * outcome of all of them together, and {@link #targets()} has the outcome of each. The run failed if a
 * target failed; {@code failureKind}, {@code failedScript}, {@code message} and {@code error} are then
 * the ones of the first target that failed. Script names of such a run start with the name of their
 * target: {@code "tenant-a: 1.0/init.groovy"}.
 *
 * @param outcome         success, skipped or failed
 * @param failureKind     why the run failed, {@code null} otherwise
 * @param executedScripts file names of the scripts executed successfully in this run, in order
 * @param failedScript    file name of the script that failed, if a script failed
 * @param message         explanation of a failure or of a skipped run
 * @param error           the underlying exception, if any
 * @param duration        how long the run took
 * @param targets         outcome of every target that was run, in the order of the runs; empty for a run
 *                        without targets
 */
public record MigrationResult(Outcome outcome, FailureKind failureKind, List<String> executedScripts,
        String failedScript, String message, Throwable error, Duration duration, List<TargetResult> targets) {

    /** The outcome of a run without targets. */
    public MigrationResult(Outcome outcome, FailureKind failureKind, List<String> executedScripts,
            String failedScript, String message, Throwable error, Duration duration) {
        this(outcome, failureKind, executedScripts, failedScript, message, error, duration, List.of());
    }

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
