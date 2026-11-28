package cz.groovybase.script;

/**
 * Kind of a migration script, derived from the file name prefix.
 */
public enum ScriptType {

    /** {@code V<version>__<description>.<ext>}: executed once, in version order. */
    VERSIONED,

    /** {@code R__<description>.<ext>}: executed again whenever its checksum changes, after all versioned scripts. */
    REPEATABLE
}
