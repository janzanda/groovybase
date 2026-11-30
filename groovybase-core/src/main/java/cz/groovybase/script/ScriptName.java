package cz.groovybase.script;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parsed script file name: {@code V<version>__<description>.<ext>} or {@code R__<description>.<ext>}.
 *
 * @param type        versioned or repeatable
 * @param version     version of a versioned script, {@code null} for a repeatable one
 * @param description free text between the double underscore and the extension
 * @param extension   file extension without the dot, lower-cased (selects the script language)
 */
public record ScriptName(ScriptType type, ScriptVersion version, String description, String extension) {

    /** Longest description that still fits the changelog columns. */
    public static final int MAX_DESCRIPTION_LENGTH = 190;

    private static final Pattern VERSIONED = Pattern.compile("V(\\d+(?:[._]\\d+)*)__(.+)\\.([A-Za-z0-9]+)");

    private static final Pattern REPEATABLE = Pattern.compile("R__(.+)\\.([A-Za-z0-9]+)");

    /**
     * Whether a file name has the form of the naming convention, so that {@link #parse(String)} is the
     * way to read it. Any other name is a free name, which only a master file can list.
     */
    public static boolean followsConvention(String fileName) {
        return fileName != null && (VERSIONED.matcher(fileName).matches() || REPEATABLE.matcher(fileName).matches());
    }

    /**
     * Parses a script file name.
     *
     * @throws ScriptValidationException if the name does not follow the naming convention
     */
    public static ScriptName parse(String fileName) {
        if (fileName == null) {
            throw new ScriptValidationException("Script has no file name");
        }
        ScriptName name;
        Matcher versioned = VERSIONED.matcher(fileName);
        Matcher repeatable = REPEATABLE.matcher(fileName);
        if (versioned.matches()) {
            name = new ScriptName(ScriptType.VERSIONED, ScriptVersion.parse(versioned.group(1)),
                    versioned.group(2), versioned.group(3).toLowerCase());
        }
        else if (repeatable.matches()) {
            name = new ScriptName(ScriptType.REPEATABLE, null, repeatable.group(1),
                    repeatable.group(2).toLowerCase());
        }
        else {
            throw new ScriptValidationException("Invalid script name '" + fileName
                    + "': expected V<version>__<description>.<ext> (e.g. V001__init-roles.groovy)"
                    + " or R__<description>.<ext>");
        }
        if (name.description().length() > MAX_DESCRIPTION_LENGTH) {
            throw new ScriptValidationException("Invalid script name '" + fileName + "': description is longer than "
                    + MAX_DESCRIPTION_LENGTH + " characters");
        }
        return name;
    }
}
