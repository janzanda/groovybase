package cz.groovybase.engine;

import java.util.Map;

import cz.groovybase.script.MigrationScript;

/**
 * Creates the variables available to a script.
 */
@FunctionalInterface
public interface ScriptBindingsFactory {

    Map<String, Object> create(MigrationScript script);
}
