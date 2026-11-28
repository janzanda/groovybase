package cz.groovybase.runner;

import java.time.Instant;

/**
 * Snapshot of the state of the current or last run of this instance.
 *
 * @param phase         where the run is
 * @param startedAt     start of the run, {@code null} while pending
 * @param finishedAt    end of the run, {@code null} until it finishes
 * @param planned       number of scripts selected for execution
 * @param executed      number of scripts executed successfully so far
 * @param currentScript script being executed right now, if any
 * @param failureKind   why the run failed, if it did
 * @param failedScript  script that failed, if any
 * @param message       explanation of a failure or of a skipped run
 */
public record MigrationState(MigrationPhase phase, Instant startedAt, Instant finishedAt, int planned, int executed,
        String currentScript, FailureKind failureKind, String failedScript, String message) {

    public static MigrationState pending() {
        return new MigrationState(MigrationPhase.PENDING, null, null, 0, 0, null, null, null, null);
    }
}
