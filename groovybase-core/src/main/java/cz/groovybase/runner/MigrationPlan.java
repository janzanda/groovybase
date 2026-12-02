package cz.groovybase.runner;

import java.util.List;

import cz.groovybase.Internal;

/**
 * The decision what to execute.
 *
 * @param toRun           scripts to execute, in execution order
 * @param upToDate        number of scripts that need no action
 * @param warnings        problems that do not stop the run (out-of-order script, tolerated checksum mismatch)
 * @param orphanedEntries identities of changelog entries that have no script any more
 */
@Internal
public record MigrationPlan(List<PlannedScript> toRun, int upToDate, List<String> warnings,
        List<String> orphanedEntries) {
}
