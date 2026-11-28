package cz.groovybase.autoconfigure;

/**
 * What happens to the application when a run fails (mode {@code auto}).
 */
public enum FailAction {

    /** The application is shut down with a non-zero exit code ({@link System#exit(int)}). */
    EXIT,

    /** The application keeps running but reports that it is not ready to accept traffic. */
    STAY_UNREADY,

    /**
     * A {@link GroovyBaseFailedException} is thrown from the listener that started the run. When the
     * run is part of the startup, the application fails to start. If the application survives the
     * exception, it stays not ready.
     */
    EXCEPTION,

    /**
     * Like {@link #EXCEPTION}, but a {@link GroovyBaseFailedError} is thrown, which code that catches
     * {@link Exception} does not intercept.
     */
    ERROR
}
