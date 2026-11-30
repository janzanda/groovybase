package cz.groovybase.script;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The validated, ordered set of scripts of one application. By default the order is: versioned scripts
 * by version, followed by repeatable scripts by description; with {@link ScriptOrder#AS_LISTED} the
 * scripts keep the order they were given in. Two scripts with the same identity (same version, or same
 * repeatable description) are rejected.
 */
public final class ScriptCatalog {

    private final List<MigrationScript> scripts;

    private final ScriptOrder order;

    private ScriptCatalog(List<MigrationScript> scripts, ScriptOrder order) {
        this.scripts = scripts;
        this.order = order;
    }

    /**
     * Loads and validates the scripts provided by a locator, in the order the locator asks for.
     *
     * @throws ScriptValidationException on an invalid script or a duplicate
     */
    public static ScriptCatalog load(ScriptLocator locator) {
        return of(locator.locate(), locator.order());
    }

    /**
     * A catalog ordered by version.
     *
     * @throws ScriptValidationException if two scripts share the same identity
     */
    public static ScriptCatalog of(Collection<MigrationScript> scripts) {
        return of(scripts, ScriptOrder.BY_VERSION);
    }

    /**
     * @throws ScriptValidationException if two scripts share the same identity
     */
    public static ScriptCatalog of(Collection<MigrationScript> scripts, ScriptOrder order) {
        Map<String, MigrationScript> byId = new LinkedHashMap<>();
        for (MigrationScript script : scripts) {
            if (order == ScriptOrder.BY_VERSION && script.hasPathIdentity()) {
                throw new ScriptValidationException("Script " + script.fileName() + " (" + script.location()
                        + ") is identified by its path and has no version to be ordered by; such scripts"
                        + " need a listed order, as a master file gives them");
            }
            MigrationScript previous = byId.putIfAbsent(script.id(), script);
            if (previous != null) {
                String what = script.hasPathIdentity() ? "Duplicate script path '" + script.fileName() + "'"
                        : script.type() == ScriptType.VERSIONED
                                ? "Duplicate script version " + script.version().canonical()
                                : "Duplicate repeatable script '" + script.description() + "'";
                throw new ScriptValidationException(what + ": " + previous.location() + " and "
                        + script.location());
            }
        }
        List<MigrationScript> ordered = new ArrayList<>(byId.values());
        if (order == ScriptOrder.BY_VERSION) {
            ordered.sort(MigrationScript.EXECUTION_ORDER);
        }
        return new ScriptCatalog(List.copyOf(ordered), order);
    }

    /** Scripts in execution order. */
    public List<MigrationScript> scripts() {
        return this.scripts;
    }

    /** What the execution order of {@link #scripts()} is based on. */
    public ScriptOrder order() {
        return this.order;
    }

    public boolean isEmpty() {
        return this.scripts.isEmpty();
    }

    public int size() {
        return this.scripts.size();
    }
}
