package cz.groovybase.script;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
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
 * @param validChecksums checksums of earlier contents of the script that are as good as the current one: a
 *                       changelog entry that says the script was executed successfully with one of them is
 *                       up to date, and the script is not executed again. Empty unless the master file
 *                       gives the script {@code validChecksum}
 */
public record MigrationScript(String id, ScriptType type, String description, String fileName, String extension,
        String location, String content, String checksum, Boolean transactional, Set<String> validChecksums) {

    /** Longest path of a script that still fits the changelog columns. */
    public static final int MAX_PATH_LENGTH = 190;

    private static final String ID_PREFIX = "P:";

    private static final Pattern NAME_WITH_EXTENSION = Pattern.compile("(.+)\\.([A-Za-z0-9]+)");

    /** A checksum as {@link Checksums#sha256(String)} writes it. */
    private static final Pattern CHECKSUM = Pattern.compile("[0-9a-f]{64}");

    public MigrationScript {
        validChecksums = Set.copyOf(validChecksums);
    }

    /** A script that accepts no checksum but its own. */
    public MigrationScript(String id, ScriptType type, String description, String fileName, String extension,
            String location, String content, String checksum, Boolean transactional) {
        this(id, type, description, fileName, extension, location, content, checksum, transactional, Set.of());
    }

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

    /**
     * This script with the given checksums accepted in place of its own, see {@link #validChecksums()}.
     * It is how a script that had to be repaired after it was executed is kept from being reported as
     * modified, and from being executed again, where its earlier content was executed.
     *
     * @param checksums checksums as the changelog stores them: 64 hexadecimal digits, in either case
     * @throws ScriptValidationException if a value is not a checksum, or if the script is repeatable: such
     *                                   a script is executed again when it changes, so there is no
     *                                   earlier content to accept
     */
    public MigrationScript withValidChecksums(Collection<String> checksums) {
        if (this.type == ScriptType.REPEATABLE) {
            throw new ScriptValidationException("Script '" + this.fileName + "' is executed again whenever it"
                    + " changes (runOnChange), so it cannot have a validChecksum: there is no earlier content"
                    + " of it to accept");
        }
        Set<String> valid = new LinkedHashSet<>();
        for (String checksum : checksums) {
            String value = checksum.strip().toLowerCase(Locale.ROOT);
            if (!CHECKSUM.matcher(value).matches()) {
                throw new ScriptValidationException("Script '" + this.fileName + "': validChecksum '" + checksum
                        + "' is not a checksum. It is the checksum the script was executed with, as the changelog"
                        + " and the message about a modified script show it: 64 hexadecimal digits");
            }
            valid.add(value);
        }
        return new MigrationScript(this.id, this.type, this.description, this.fileName, this.extension,
                this.location, this.content, this.checksum, this.transactional, valid);
    }

    @Override
    public String toString() {
        return this.fileName;
    }
}
