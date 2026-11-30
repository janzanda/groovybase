package cz.groovybase.script;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A script found in one of the configured locations or listed in a master file.
 *
 * <p>A script is identified in one of two ways. A file named by the convention
 * ({@code V<version>__<description>.<ext>}, {@code R__<description>.<ext>}) is identified by its version
 * or its description, wherever it lies. Any other file, which only a master file can list, is identified
 * by its path, see {@link #ofPath(String, String, String, boolean)}.
 *
 * @param id            identity of the script in the changelog: {@code V:<normalized version>},
 *                      {@code R:<description>} or {@code P:<path>}. Renaming the description of a
 *                      versioned script therefore keeps its identity; changing the version, or the path
 *                      of a script identified by its path, does not
 * @param type          executed once or repeatable
 * @param version       version of a script named {@code V<version>__...}, otherwise {@code null}
 * @param description   description part of the file name; for a script identified by its path, the file
 *                      name without the extension
 * @param fileName      name the script goes by in messages and in the changelog: the file name including
 *                      the extension; for a script identified by its path, that path
 * @param extension     lower-cased file extension, selects the script language
 * @param location      where the script was loaded from (for messages only)
 * @param content       script source
 * @param checksum      SHA-256 of the normalized content
 * @param transactional per-script transaction override from the script header, {@code null} if not set
 */
public record MigrationScript(String id, ScriptType type, ScriptVersion version, String description,
        String fileName, String extension, String location, String content, String checksum,
        Boolean transactional) {

    /** Longest path of a script identified by its path that still fits the changelog columns. */
    public static final int MAX_PATH_LENGTH = 190;

    private static final String PATH_ID_PREFIX = "P:";

    private static final Pattern NAME_WITH_EXTENSION = Pattern.compile("(.+)\\.([A-Za-z0-9]+)");

    /**
     * Execution order: versioned scripts by version, then repeatable scripts by description. It needs a
     * version for every script that is executed once, so it does not apply to scripts identified by
     * their path.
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
        String id = name.type() == ScriptType.VERSIONED ? "V:" + name.version().canonical()
                : "R:" + name.description();
        return new MigrationScript(id, name.type(), name.version(), name.description(), fileName, name.extension(),
                location, content, Checksums.sha256(content), directives.transactional());
    }

    /**
     * Creates a script that is identified by its path, from its raw bytes (UTF-8).
     *
     * @throws ScriptValidationException if the path or a header directive is invalid
     */
    public static MigrationScript ofPath(String path, String location, byte[] bytes, boolean repeatable) {
        return ofPath(path, location, new String(bytes, StandardCharsets.UTF_8), repeatable);
    }

    /**
     * Creates a script that is identified by its path instead of by a version or a description in its
     * file name. The file name is free; it only needs an extension, which selects the script language.
     *
     * @param path       path the script is known by, with {@code /} as the separator; it must be the same
     *                   wherever the application runs, because it is the identity of the script
     * @param repeatable whether the script is executed again when its content changes
     * @throws ScriptValidationException if the path or a header directive is invalid
     */
    public static MigrationScript ofPath(String path, String location, String content, boolean repeatable) {
        if (path.length() > MAX_PATH_LENGTH) {
            throw new ScriptValidationException("Script path '" + path + "' is longer than " + MAX_PATH_LENGTH
                    + " characters");
        }
        String file = path.substring(path.lastIndexOf('/') + 1);
        Matcher name = NAME_WITH_EXTENSION.matcher(file);
        if (!name.matches()) {
            throw new ScriptValidationException("Script '" + path + "' has no file extension to tell its language"
                    + " by (for example .groovy)");
        }
        ScriptDirectives directives = ScriptDirectives.parse(path, content);
        return new MigrationScript(PATH_ID_PREFIX + path, repeatable ? ScriptType.REPEATABLE : ScriptType.VERSIONED,
                null, name.group(1), path, name.group(2).toLowerCase(), location, content,
                Checksums.sha256(content), directives.transactional());
    }

    /** Whether the script is identified by its path rather than by a version or a description. */
    public boolean hasPathIdentity() {
        return this.id.startsWith(PATH_ID_PREFIX);
    }

    @Override
    public String toString() {
        return this.fileName;
    }
}
