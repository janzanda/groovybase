package cz.groovybase.engine;

import java.util.Map;

import javax.script.Bindings;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;

import cz.groovybase.script.MigrationScript;

/**
 * Runs {@code .groovy} scripts through the JSR-223 Groovy engine ({@code groovy-jsr223}).
 *
 * <p>Every script gets an engine of its own, so scripts do not share compiled classes or state.
 * Scripts are compiled against the application class loader and can therefore import and use any
 * class of the application.
 */
public class GroovyScriptExecutor implements ScriptExecutor {

    /** File extension handled by this executor. */
    public static final String EXTENSION = "groovy";

    private final ClassLoader classLoader;

    /** Uses the context class loader of the thread that runs the scripts. */
    public GroovyScriptExecutor() {
        this(null);
    }

    /**
     * @param classLoader class loader scripts are compiled against, typically the one of the
     *                    application context
     */
    public GroovyScriptExecutor(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    @Override
    public boolean supports(MigrationScript script) {
        return EXTENSION.equals(script.extension());
    }

    @Override
    public void execute(MigrationScript script, Map<String, Object> bindings) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        ClassLoader loader = this.classLoader != null ? this.classLoader : previous;
        // The Groovy engine derives its class loader from the thread context class loader.
        thread.setContextClassLoader(loader);
        try {
            ScriptEngine engine = new ScriptEngineManager(loader).getEngineByName("groovy");
            if (engine == null) {
                throw new IllegalStateException("No JSR-223 engine named 'groovy' was found;"
                        + " org.apache.groovy:groovy-jsr223 must be on the classpath");
            }
            Bindings engineBindings = engine.createBindings();
            engineBindings.putAll(bindings);
            engineBindings.put(ScriptEngine.FILENAME, engineFileName(script));
            engine.eval(script.content(), engineBindings);
        }
        catch (ScriptException ex) {
            // The engine wraps whatever the script threw, possibly more than once; report the original.
            Throwable cause = ex;
            while (cause instanceof ScriptException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof Exception original) {
                throw original;
            }
            throw ex;
        }
        finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * Name under which the script is compiled; it shows up in stack traces. Groovy derives a class
     * name from it, so characters that are not valid there (dots of a version, dashes) are replaced.
     */
    static String engineFileName(MigrationScript script) {
        String name = script.fileName();
        String base = name.substring(0, name.lastIndexOf('.'));
        return base.replaceAll("[^A-Za-z0-9_]", "_") + "." + EXTENSION;
    }
}
