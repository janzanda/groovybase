package cz.groovybase.runner;

/**
 * What to do with changelog entries that have no script any more: the script was taken off the list,
 * or it was moved or renamed and is a new script under its new path.
 */
public enum OrphanedEntriesAction {

    /** Leave them in the changelog and mention them in the log at every run. */
    KEEP,

    /**
     * Delete them from the changelog. If the script of a deleted entry is listed again later, it is a
     * script that was never executed.
     */
    DELETE
}
