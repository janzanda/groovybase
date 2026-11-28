package cz.groovybase.autoconfigure;

/**
 * How groovybase runs.
 */
public enum GroovyBaseMode {

    /** Scripts run inside the application after it has started. */
    AUTO,

    /**
     * The application starts without a web server, runs the scripts and exits with an exit code
     * that tells whether they succeeded. For jobs.
     */
    RUN_ONCE,

    /** groovybase does nothing. */
    OFF
}
