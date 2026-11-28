package cz.groovybase.script;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;

/**
 * A script found in one of the configured locations.
 *
 * @param type          versioned or repeatable
 * @param version       version of a versioned script, {@code null} for a repeatable one
 * @param description   description part of the file name
 * @param fileName      file name including the extension
 * @param extension     lower-cased file extension, selects the script language
 * @param location      where the script was loaded from (for messages only)
 * @param content       script source
 * @param checksum      SHA-256 of the normalized content
 * @param transactional per-script transaction override from the script header, {@code null} if not set
 */
public record MigrationScript(ScriptType type, ScriptVersion version, String description, String fileName,
        String extension, String location, String content, String checksum, Boolean transactional) {

    /**
     * Execution order: versioned scripts by version, then repeatable scripts by description.
     */
    public static final Comparator<MigrationScript> EXECUTION_ORDER = Comparator
            .comparing(MigrationScript::type)
            .thenComparing((left, right) -> left.type() == ScriptType.VERSIONED
                    ? left.version().compareTo(right.version())
                    : left.description().compareTo(right.description()));

    /**
     * Creates a script from its file name and raw bytes (UTF-8).
     *
     * @throws ScriptValidationException if the name or a header directive is invalid
     */
    public static MigrationScript of(String fileName, String location, byte[] bytes) {
        return of(fileName, location, new String(bytes, StandardCharsets.UTF_8));
    }

    /**
     * Creates a script from its file name and source text.
     *
     * @throws ScriptValidationException if the name or a header directive is invalid
     */
    public static MigrationScript of(String fileName, String location, String content) {
        ScriptName name = ScriptName.parse(fileName);
        ScriptDirectives directives = ScriptDirectives.parse(fileName, content);
        return new MigrationScript(name.type(), name.version(), name.description(), fileName, name.extension(),
                location, content, Checksums.sha256(content), directives.transactional());
    }

    /**
     * Identity of the script in the changelog: {@code V:<normalized version>} or {@code R:<description>}.
     * Renaming the description of a versioned script therefore keeps its identity, changing the version
     * does not.
     */
    public String id() {
        return this.type == ScriptType.VERSIONED ? "V:" + this.version.canonical() : "R:" + this.description;
    }

    @Override
    public String toString() {
        return this.fileName;
    }
}
