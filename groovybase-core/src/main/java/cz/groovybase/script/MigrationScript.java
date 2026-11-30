package cz.groovybase.script;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A script listed in a master file.
 *
 * <p>A script is identified by its path. The name of the file is free and says nothing about the
 * script; it only needs an extension, which selects the script language.
 *
 * @param id            identity of the script in the changelog: {@code P:<path>}. A script that is moved
 *                      or renamed is therefore a new script
 * @param type          executed once or repeatable
 * @param description   name of the file without its directories and without the extension
 * @param fileName      name the script goes by in messages and in the changelog: its path
 * @param extension     lower-cased file extension, selects the script language
 * @param location      where the script was loaded from (for messages only)
 * @param content       script source
 * @param checksum      SHA-256 of the normalized content
 * @param transactional per-script transaction override from the script header, {@code null} if not set
 */
public record MigrationScript(String id, ScriptType type, String description, String fileName, String extension,
        String location, String content, String checksum, Boolean transactional) {

    /** Longest path of a script that still fits the changelog columns. */
    public static final int MAX_PATH_LENGTH = 190;

    private static final String ID_PREFIX = "P:";

    private static final Pattern NAME_WITH_EXTENSION = Pattern.compile("(.+)\\.([A-Za-z0-9]+)");

    /**
     * Creates a script from its path and raw bytes (UTF-8).
     *
     * @throws ScriptValidationException if the path or a header directive is invalid
     */
    public static MigrationScript of(String path, String location, byte[] bytes, boolean repeatable) {
        return of(path, location, new String(bytes, StandardCharsets.UTF_8), repeatable);
    }

    /**
     * Creates a script from its path and source text.
     *
     * @param path       path the script is known by, with {@code /} as the separator; it must be the same
     *                   wherever the application runs, because it is the identity of the script
     * @param repeatable whether the script is executed again when its content changes
     * @throws ScriptValidationException if the path or a header directive is invalid
     */
    public static MigrationScript of(String path, String location, String content, boolean repeatable) {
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
        return new MigrationScript(ID_PREFIX + path, repeatable ? ScriptType.REPEATABLE : ScriptType.VERSIONED,
                name.group(1), path, name.group(2).toLowerCase(), location, content, Checksums.sha256(content),
                directives.transactional());
    }

    @Override
    public String toString() {
        return this.fileName;
    }
}
