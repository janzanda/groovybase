package cz.groovybase.script;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import cz.groovybase.Internal;

/**
 * Per-script settings written as comments in the script header.
 *
 * <p>A directive is a line comment of the form {@code // groovybase: <key>=<value>} placed before the
 * first line of code (only blank lines and other line comments may precede it). Supported keys:
 * <ul>
 * <li>{@code transactional=true|false} overrides the global transaction setting for this script.</li>
 * </ul>
 * An unknown key or value is an error, so that a typo cannot silently change how a script runs.
 */
@Internal
public final class ScriptDirectives {

    private static final Pattern DIRECTIVE = Pattern.compile("//\\s*groovybase\\s*:(.*)", Pattern.CASE_INSENSITIVE);

    private static final Pattern KEY_VALUE = Pattern.compile("\\s*([A-Za-z-]+)\\s*=\\s*(\\S+)\\s*");

    private final Boolean transactional;

    private ScriptDirectives(Boolean transactional) {
        this.transactional = transactional;
    }

    /** {@code true}/{@code false} if the script sets it explicitly, {@code null} to use the global default. */
    public Boolean transactional() {
        return this.transactional;
    }

    /**
     * Reads the directives from the header of a script.
     *
     * @throws ScriptValidationException on an unknown or malformed directive
     */
    public static ScriptDirectives parse(String fileName, String content) {
        Boolean transactional = null;
        for (String rawLine : Checksums.normalize(content).split("\n")) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (!line.startsWith("//")) {
                break;
            }
            Matcher directive = DIRECTIVE.matcher(line);
            if (!directive.matches()) {
                continue;
            }
            Matcher keyValue = KEY_VALUE.matcher(directive.group(1));
            if (!keyValue.matches()) {
                throw new ScriptValidationException("Script '" + fileName + "': malformed directive '" + line
                        + "', expected '// groovybase: <key>=<value>'");
            }
            String key = keyValue.group(1).toLowerCase();
            String value = keyValue.group(2).toLowerCase();
            if (!key.equals("transactional")) {
                throw new ScriptValidationException("Script '" + fileName + "': unknown directive '" + key
                        + "' (supported: transactional)");
            }
            if (!value.equals("true") && !value.equals("false")) {
                throw new ScriptValidationException("Script '" + fileName + "': directive 'transactional' must be"
                        + " true or false, got '" + keyValue.group(2) + "'");
            }
            transactional = Boolean.valueOf(value);
        }
        return new ScriptDirectives(transactional);
    }
}
