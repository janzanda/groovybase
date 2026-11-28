package cz.groovybase.script;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The validated, ordered set of scripts of one application: versioned scripts by version, followed by
 * repeatable scripts by description. Two scripts with the same identity (same version, or same
 * repeatable description) are rejected.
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
     * @throws ScriptValidationException if two scripts share the same identity
     */
    public static ScriptCatalog of(Collection<MigrationScript> scripts) {
        Map<String, MigrationScript> byId = new LinkedHashMap<>();
        for (MigrationScript script : scripts) {
            MigrationScript previous = byId.putIfAbsent(script.id(), script);
            if (previous != null) {
                String what = script.type() == ScriptType.VERSIONED
                        ? "Duplicate script version " + script.version().canonical()
                        : "Duplicate repeatable script '" + script.description() + "'";
                throw new ScriptValidationException(what + ": " + previous.location() + " and "
                        + script.location());
            }
        }
        List<MigrationScript> sorted = new ArrayList<>(byId.values());
        sorted.sort(MigrationScript.EXECUTION_ORDER);
        return new ScriptCatalog(List.copyOf(sorted));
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
