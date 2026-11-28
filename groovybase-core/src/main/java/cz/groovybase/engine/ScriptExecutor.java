package cz.groovybase.engine;

import java.util.Map;

import cz.groovybase.script.MigrationScript;

/**
 * Runs scripts of one language. This is the extension point for supporting languages other than
 * Groovy: register another implementation and it is picked by the file extension of the script.
 */
public interface ScriptExecutor {

    /** Whether this executor can run the given script (normally decided by its file extension). */
    boolean supports(MigrationScript script);

    /**
     * Runs the script with the given variables. Any exception means the script failed.
     */
    void execute(MigrationScript script, Map<String, Object> bindings) throws Exception;
}
