package cz.groovybase.script;

import java.util.List;

/**
 * Finds the scripts to consider. The returned list does not have to be sorted or free of duplicates;
 * {@link ScriptCatalog} takes care of both.
 */
@FunctionalInterface
public interface ScriptLocator {

    /**
     * @throws ScriptValidationException if a script cannot be read or has an invalid name
     */
    List<MigrationScript> locate();
}
