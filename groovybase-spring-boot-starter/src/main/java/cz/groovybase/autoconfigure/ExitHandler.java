package cz.groovybase.autoconfigure;

/**
 * Ends the application with an exit code (see {@link ExitCodes}). The default implementation closes
 * the application context and calls {@link System#exit(int)}; define a bean of this type to do
 * something else, for example to throw an exception instead of ending the JVM in tests.
 */
@FunctionalInterface
public interface ExitHandler {

    void exit(int exitCode);
}
