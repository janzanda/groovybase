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
 * <li>{@code log} an SLF4J logger named {@code groovybase.script.<script name>}</li>
 * <li>{@code env} the {@link org.springframework.core.env.Environment}</li>
 * <li>{@code jdbc} a {@link JdbcTemplate}, if the application has a database</li>
 * <li>{@code tx} a {@link TransactionTemplate} for scripts that manage transactions themselves, if the
 * application has a transaction manager</li>
 * <li>{@code scriptName} the file name of the script</li>
 * </ul>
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
     * Logger name of a script: its path without the extension, with dots replaced so that a directory
     * such as {@code 1.0} does not create logger hierarchy levels.
     */
    public static String loggerName(MigrationScript script) {
        String name = script.fileName();
        return LOGGER_PREFIX + name.substring(0, name.lastIndexOf('.')).replace('.', '_');
    }
}
