package cz.groovybase.script;

import java.util.List;

/**
 * Finds the scripts to consider. The returned list does not have to be sorted or free of duplicates;
 * {@link ScriptCatalog} takes care of both. A locator whose list is already in the order of execution
 * says so with {@link #order()}.
 */
@FunctionalInterface
public interface ScriptLocator {

    /**
     * @throws ScriptValidationException if a script cannot be read or has an invalid name
     */
    List<MigrationScript> locate();

    /** How the located scripts are ordered for execution; by version unless the locator says otherwise. */
    default ScriptOrder order() {
        return ScriptOrder.BY_VERSION;
    }
}
