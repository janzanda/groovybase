package cz.groovybase.script;

import java.util.List;

/**
 * Finds the scripts to consider, in the order in which they are to be executed. The list does not have
 * to be free of duplicates; {@link ScriptCatalog} rejects them.
 */
@FunctionalInterface
public interface ScriptLocator {

    /**
     * @throws ScriptValidationException if a script cannot be read or is invalid
     */
    List<MigrationScript> locate();
}
