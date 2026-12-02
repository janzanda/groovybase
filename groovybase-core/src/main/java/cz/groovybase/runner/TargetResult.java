package cz.groovybase.runner;

import cz.groovybase.targets.MigrationTarget;

/**
 * Outcome of the run on one target.
 *
 * @param target name of the target, see {@link MigrationTarget#name()}
 * @param result what happened there: the scripts executed on this target under their own file names,
 *               the failure, the duration
 */
public record TargetResult(String target, MigrationResult result) {
}
