package cz.groovybase.script;

/**
 * What decides the order in which the scripts of an application are executed.
 */
public enum ScriptOrder {

    /** Versioned scripts by version, followed by repeatable scripts by description. */
    BY_VERSION,

    /** The order in which the {@link ScriptLocator} returned them, for example the order of a master file. */
    AS_LISTED
}
