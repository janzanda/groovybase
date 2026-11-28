package cz.groovybase.autoconfigure;

import org.springframework.boot.ExitCodeGenerator;

import cz.groovybase.runner.MigrationResult;

/**
 * Thrown when a run failed and {@code groovybase.fail-action=error}. Being an {@link Error}, it is
 * not intercepted by code that catches {@link Exception}.
 *
 * <p>It implements {@link ExitCodeGenerator}: when it makes the startup fail, Spring Boot ends a
 * standard {@code main} with the exit code of the failure (see {@link ExitCodes}).
 */
public class GroovyBaseFailedError extends Error implements ExitCodeGenerator {

    private static final long serialVersionUID = 1L;

    private final transient MigrationResult result;

    private final int exitCode;

    public GroovyBaseFailedError(MigrationResult result) {
        super(GroovyBaseFailedException.describe(result), result.error());
        this.result = result;
        this.exitCode = ExitCodes.of(result);
    }

    /** The failed run. */
    public MigrationResult result() {
        return this.result;
    }

    @Override
    public int getExitCode() {
        return this.exitCode;
    }
}
