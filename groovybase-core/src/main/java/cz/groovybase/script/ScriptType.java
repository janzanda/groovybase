package cz.groovybase.script;

/**
 * Kind of a migration script. It is derived from the file name prefix; for a script that a master file
 * lists under a free name, from its {@code runOnChange} attribute.
 */
public enum ScriptType {

    /**
     * Executed once: {@code V<version>__<description>.<ext>}, in version order, or a freely named script
     * of a master file, which has no version.
     */
    VERSIONED,

    /**
     * Executed again whenever its checksum changes: {@code R__<description>.<ext>}, after all versioned
     * scripts, or a freely named script of a master file with {@code runOnChange}.
     */
    REPEATABLE
}
