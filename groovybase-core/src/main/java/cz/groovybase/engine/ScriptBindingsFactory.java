package cz.groovybase.engine;

import java.util.Map;

import cz.groovybase.script.MigrationScript;

/**
 * Creates the variables available to a script.
 *
 * <p>The runner adds the variable {@code lock} ({@link cz.groovybase.lock.ScriptLock}) to them, unless
 * the factory has defined a variable of that name itself.
 */
@FunctionalInterface
public interface ScriptBindingsFactory {

    Map<String, Object> create(MigrationScript script);
}
