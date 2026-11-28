package cz.groovybase.runner;

import cz.groovybase.script.MigrationScript;

/**
 * A script selected for execution and the reason why.
 */
public record PlannedScript(MigrationScript script, Reason reason) {

    public enum Reason {

        /** The script has never been executed. */
        NEW,

        /** The last execution failed. */
        RETRY_AFTER_FAILURE,

        /** A repeatable script whose content changed since its last execution. */
        CHANGED
    }
}
