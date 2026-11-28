package cz.groovybase.dependency;

/**
 * Result of one dependency check.
 *
 * @param available whether the dependency can be used
 * @param detail    short human-readable explanation, used in log messages
 */
public record DependencyStatus(boolean available, String detail) {

    public static DependencyStatus up() {
        return new DependencyStatus(true, "available");
    }

    public static DependencyStatus up(String detail) {
        return new DependencyStatus(true, detail);
    }

    public static DependencyStatus down(String detail) {
        return new DependencyStatus(false, detail);
    }
}
