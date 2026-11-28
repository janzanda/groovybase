package cz.groovybase.jdbc;

import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import cz.groovybase.GroovyBaseException;

/**
 * Small helpers shared by the JDBC changelog and lock: table name validation, table creation that
 * tolerates another instance creating the same table at the same moment, and the transaction template
 * used for groovybase's own bookkeeping.
 */
public final class JdbcTables {

    private static final Logger log = LoggerFactory.getLogger(JdbcTables.class);

    private static final Pattern TABLE_NAME = Pattern
            .compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private JdbcTables() {
    }

    /**
     * Table names come from configuration and are concatenated into SQL, so only plain identifiers
     * (optionally schema-qualified) are accepted.
     */
    public static String requireValidName(String table) {
        if (table == null || !TABLE_NAME.matcher(table).matches()) {
            throw new IllegalArgumentException("Invalid table name '" + table
                    + "': expected a plain identifier, optionally prefixed with a schema (SCHEMA.TABLE)");
        }
        return table;
    }

    /** Table name without the schema prefix, for deriving constraint names. */
    public static String simpleName(String table) {
        return table.substring(table.indexOf('.') + 1);
    }

    /**
     * Transactions for groovybase's own tables. They always run on a connection of their own and commit
     * immediately, independently of the application's transaction manager and of the pool's auto-commit
     * setting. They must not be started while a script transaction is active on the same thread.
     */
    public static TransactionOperations newBookkeepingTransactions(DataSource dataSource) {
        TransactionTemplate template = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /**
     * Creates the table unless it already exists. Safe to call from several instances concurrently:
     * if the creation fails because another instance was faster, that is fine.
     */
    public static void ensureExists(JdbcOperations jdbc, TransactionOperations tx, String table, String ddl) {
        if (exists(jdbc, tx, table)) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> jdbc.execute(ddl));
            log.info("Created table {}", table);
        }
        catch (DataAccessException | TransactionException ex) {
            if (!exists(jdbc, tx, table)) {
                throw new GroovyBaseException("Cannot create table " + table, ex);
            }
            log.debug("Table {} was created concurrently by another instance", table);
        }
    }

    private static boolean exists(JdbcOperations jdbc, TransactionOperations tx, String table) {
        try {
            tx.executeWithoutResult(
                    status -> jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE 1 = 0", Long.class));
            return true;
        }
        catch (DataAccessException ex) {
            return false;
        }
    }
}
