package cz.groovybase.script;

/**
 * Whether a script is executed once or again whenever it changes. The {@code runOnChange} attribute of
 * its entry in the master file decides.
 */
public enum ScriptType {

    /** Executed once. The changelog stores this name. */
    VERSIONED,

    /** Executed again whenever its checksum changes. */
    REPEATABLE
}
