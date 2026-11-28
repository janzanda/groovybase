package cz.groovybase.script;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Version of a versioned script.
 *
 * <p>A version consists of numeric segments separated by {@code .} or {@code _} (for example {@code 001},
 * {@code 1.2}, {@code 2026_11_28}). Versions are compared numerically segment by segment, never
 * alphabetically, and trailing zero segments are insignificant: {@code 1}, {@code 001} and {@code 1.0}
 * are the same version.
 */
public final class ScriptVersion implements Comparable<ScriptVersion> {

    private static final Pattern FORMAT = Pattern.compile("\\d+(?:[._]\\d+)*");

    private final String raw;

    private final List<BigInteger> segments;

    private ScriptVersion(String raw, List<BigInteger> segments) {
        this.raw = raw;
        this.segments = segments;
    }

    /**
     * Parses a version as written in a script file name.
     *
     * @throws IllegalArgumentException if the text is not a valid version
     */
    public static ScriptVersion parse(String raw) {
        if (raw == null || !FORMAT.matcher(raw).matches()) {
            throw new IllegalArgumentException("Invalid script version '" + raw
                    + "': expected numeric segments separated by '.' or '_'");
        }
        List<BigInteger> segments = new ArrayList<>();
        for (String part : raw.split("[._]")) {
            segments.add(new BigInteger(part));
        }
        while (segments.size() > 1 && segments.get(segments.size() - 1).signum() == 0) {
            segments.remove(segments.size() - 1);
        }
        return new ScriptVersion(raw, List.copyOf(segments));
    }

    /** The version exactly as written in the file name, e.g. {@code 001}. */
    public String raw() {
        return this.raw;
    }

    /** Normalized form used as the identity of the script, e.g. {@code 1} for {@code 001} or {@code 1.0}. */
    public String canonical() {
        return this.segments.stream().map(BigInteger::toString).collect(Collectors.joining("."));
    }

    @Override
    public int compareTo(ScriptVersion other) {
        int length = Math.max(this.segments.size(), other.segments.size());
        for (int i = 0; i < length; i++) {
            BigInteger mine = i < this.segments.size() ? this.segments.get(i) : BigInteger.ZERO;
            BigInteger theirs = i < other.segments.size() ? other.segments.get(i) : BigInteger.ZERO;
            int result = mine.compareTo(theirs);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof ScriptVersion other && this.segments.equals(other.segments);
    }

    @Override
    public int hashCode() {
        return this.segments.hashCode();
    }

    @Override
    public String toString() {
        return this.raw;
    }
}
