package cz.groovybase.targets;

/**
 * What to do with the targets that have not been run yet when a target fails.
 */
public enum TargetFailureAction {

    /** Do not run them. The run ends with the failure of that target. */
    STOP,

    /**
     * Run them all. The run still fails, with the failure of the first target that failed; which
     * targets succeeded and which did not is in the result of the run.
     */
    CONTINUE
}
