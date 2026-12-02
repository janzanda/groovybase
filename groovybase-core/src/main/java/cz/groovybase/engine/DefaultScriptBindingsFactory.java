package cz.groovybase.engine;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import cz.groovybase.script.MigrationScript;

/**
 * The standard variables of a script:
 * <ul>
 * <li>{@code ctx} the {@link ApplicationContext} ({@code ctx.getBean(...)})</li>
 * <li>{@code log} an SLF4J logger named after the script, see {@link #loggerName(MigrationScript)}</li>
 * <li>{@code env} the {@link org.springframework.core.env.Environment}</li>
 * <li>{@code jdbc} a {@link JdbcTemplate}, if the application has a database</li>
 * <li>{@code tx} a {@link TransactionTemplate} for scripts that manage transactions themselves, if the
 * application has a transaction manager</li>
 * <li>{@code scriptName} the file name of the script</li>
 * </ul>
 *
 * <p>One more variable does not come from here: the runner adds {@code lock}, a
 * {@link cz.groovybase.lock.ScriptLock}, to the variables of every script, whichever factory made them.
 */
public class DefaultScriptBindingsFactory implements ScriptBindingsFactory {

    /** Prefix of the loggers handed to scripts. */
    public static final String LOGGER_PREFIX = "groovybase.script.";

    private final ApplicationContext applicationContext;

    private final JdbcTemplate jdbcTemplate;

    private final TransactionTemplate transactionTemplate;

    /**
     * @param jdbcTemplate        bound as {@code jdbc}; {@code null} leaves the variable undefined
     * @param transactionTemplate bound as {@code tx}; {@code null} leaves the variable undefined
     */
    public DefaultScriptBindingsFactory(ApplicationContext applicationContext, JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate) {
        this.applicationContext = applicationContext;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public Map<String, Object> create(MigrationScript script) {
        Map<String, Object> bindings = new LinkedHashMap<>();
        bindings.put("ctx", this.applicationContext);
        bindings.put("log", LoggerFactory.getLogger(loggerName(script)));
        bindings.put("env", this.applicationContext.getEnvironment());
        if (this.jdbcTemplate != null) {
            bindings.put("jdbc", this.jdbcTemplate);
        }
        if (this.transactionTemplate != null) {
            bindings.put("tx", this.transactionTemplate);
        }
        bindings.put("scriptName", script.fileName());
        return bindings;
    }

    /**
     * Logger name of a script: {@code groovybase.script.} and its path without the extension, with the
     * directories of the path as levels of the logger hierarchy. {@code 1.0/init-roles.groovy} gets
     * {@code groovybase.script.1_0.init-roles}, so a log level set for {@code groovybase.script.1_0}
     * applies to every script of that directory.
     *
     * <p>A dot inside a name is replaced by {@code _}: the directory {@code 1.0} is one level, not two.
     * The prefix of a path that has one is a level as well, without its colon:
     * {@code classpath:/shared/audit.groovy} gets {@code groovybase.script.classpath.shared.audit}.
     */
    public static String loggerName(MigrationScript script) {
        String name = script.fileName();
        String path = name.substring(0, name.lastIndexOf('.')).replace('.', '_');
        StringBuilder levels = new StringBuilder();
        for (String level : path.split("[/:]+")) {
            if (!level.isEmpty()) {
                levels.append(levels.isEmpty() ? "" : ".").append(level);
            }
        }
        return LOGGER_PREFIX + levels;
    }
}
