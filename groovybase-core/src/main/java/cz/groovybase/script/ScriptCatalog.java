package cz.groovybase.script;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The validated set of scripts of one application, in the order of execution, which is the order the
 * scripts were given in. Two scripts with the same path are rejected.
 */
public final class ScriptCatalog {

    private final List<MigrationScript> scripts;

    private ScriptCatalog(List<MigrationScript> scripts) {
        this.scripts = scripts;
    }

    /**
     * Loads and validates the scripts provided by a locator.
     *
     * @throws ScriptValidationException on an invalid script or a duplicate
     */
    public static ScriptCatalog load(ScriptLocator locator) {
        return of(locator.locate());
    }

    /**
     * @param scripts scripts in the order of execution
     * @throws ScriptValidationException if two scripts have the same path
     */
    public static ScriptCatalog of(Collection<MigrationScript> scripts) {
        Map<String, MigrationScript> byId = new LinkedHashMap<>();
        for (MigrationScript script : scripts) {
            MigrationScript previous = byId.putIfAbsent(script.id(), script);
            if (previous != null) {
                throw new ScriptValidationException("Duplicate script path '" + script.fileName() + "': "
                        + previous.location() + " and " + script.location());
            }
        }
        return new ScriptCatalog(List.copyOf(byId.values()));
    }

    /** Scripts in execution order. */
    public List<MigrationScript> scripts() {
        return this.scripts;
    }

    public boolean isEmpty() {
        return this.scripts.isEmpty();
    }

    public int size() {
        return this.scripts.size();
    }
}
