package cz.groovybase.changelog;

import java.time.Instant;

import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptType;

/**
 * One row of the changelog table: the last execution of one script.
 *
 * @param scriptId     identity of the script, see {@link MigrationScript#id()}
 * @param type         executed once or repeatable
 * @param version      version as written in the file name, {@code null} for scripts without one
 * @param description  {@link MigrationScript#description()} at the time of the execution
 * @param fileName     {@link MigrationScript#fileName()} at the time of the execution
 * @param checksum     SHA-256 of the normalized content that was executed
 * @param status       outcome of the last execution
 * @param executedAt   start of the last execution
 * @param durationMs   duration of the last execution in milliseconds
 * @param errorMessage error of a failed execution, otherwise {@code null}
 * @param executedBy   host/instance that executed the script
 * @param execCount    number of executions so far, including failed ones
 */
public record ChangelogEntry(String scriptId, ScriptType type, String version, String description, String fileName,
        String checksum, ExecutionStatus status, Instant executedAt, long durationMs, String errorMessage,
        String executedBy, int execCount) {

    /** Longest error message stored; longer messages are cut. */
    public static final int MAX_ERROR_LENGTH = 2000;

    /** Length an error message is cut to for a store that refused the entry with the longer one. */
    public static final int SHORT_ERROR_LENGTH = 500;

    public static ChangelogEntry success(MigrationScript script, Instant executedAt, long durationMs,
            String executedBy) {
        return of(script, ExecutionStatus.SUCCESS, executedAt, durationMs, null, executedBy);
    }

    public static ChangelogEntry failure(MigrationScript script, Instant executedAt, long durationMs,
            String errorMessage, String executedBy) {
        String message = errorMessage != null ? errorMessage : "(no message)";
        if (message.length() > MAX_ERROR_LENGTH) {
            message = message.substring(0, MAX_ERROR_LENGTH - 3) + "...";
        }
        return of(script, ExecutionStatus.FAILED, executedAt, durationMs, message, executedBy);
    }

    private static ChangelogEntry of(MigrationScript script, ExecutionStatus status, Instant executedAt,
            long durationMs, String errorMessage, String executedBy) {
        return new ChangelogEntry(script.id(), script.type(),
                script.version() != null ? script.version().raw() : null, script.description(), script.fileName(),
                script.checksum(), status, executedAt, durationMs, errorMessage, executedBy, 1);
    }

    /**
     * This entry with its error message cut to {@link #SHORT_ERROR_LENGTH} characters, or this entry
     * itself if the message is not longer than that. 500 characters take at most 1500 bytes in UTF-8.
     */
    public ChangelogEntry withShortErrorMessage() {
        if (this.errorMessage == null || this.errorMessage.length() <= SHORT_ERROR_LENGTH) {
            return this;
        }
        int end = SHORT_ERROR_LENGTH - 3;
        if (Character.isHighSurrogate(this.errorMessage.charAt(end - 1))) {
            end--;
        }
        return new ChangelogEntry(this.scriptId, this.type, this.version, this.description, this.fileName,
                this.checksum, this.status, this.executedAt, this.durationMs,
                this.errorMessage.substring(0, end) + "...", this.executedBy, this.execCount);
    }
}
