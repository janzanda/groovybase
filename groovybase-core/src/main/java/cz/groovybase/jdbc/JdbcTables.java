package cz.groovybase.jdbc;

import java.util.List;
import java.util.function.Supplier;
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
import cz.groovybase.Internal;

/**
 * Small helpers shared by the JDBC changelog and lock: table name validation, table creation that
 * tolerates another instance creating the same table at the same moment, and the transaction template
 * used for groovybase's own bookkeeping.
 */
@Internal
public final class JdbcTables {

    private static final Logger log = LoggerFactory.getLogger(JdbcTables.class);

    private static final Pattern TABLE_NAME = Pattern
            .compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private static final String HSQLDB_IN_MEMORY = "jdbc:hsqldb:mem:";

    private static final String SQLITE = "jdbc:sqlite:";

    private static final String ELLIPSIS = "...";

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
     *
     * @param ddl supplies the {@code CREATE TABLE} statement; only asked when the table is missing
     */
    public static void ensureExists(JdbcOperations jdbc, TransactionOperations tx, String table,
            Supplier<String> ddl) {
        if (exists(jdbc, tx, table)) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> jdbc.execute(ddl.get()));
            log.info("Created table {}", table);
        }
        catch (DataAccessException | TransactionException ex) {
            if (!exists(jdbc, tx, table)) {
                throw new GroovyBaseException("Cannot create table " + table, ex);
            }
            log.debug("Table {} was created concurrently by another instance", table);
        }
    }

    /**
     * Cuts a text so that it takes at most {@code maxBytes} bytes in UTF-8. A text that had to be cut
     * ends with three dots; no character is cut in half.
     */
    public static String truncateUtf8(String text, int maxBytes) {
        if (text == null || utf8Length(text) <= maxBytes) {
            return text;
        }
        int end = 0;
        int bytes = ELLIPSIS.length();
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            bytes += utf8Length(codePoint);
            if (bytes > maxBytes) {
                break;
            }
            end += Character.charCount(codePoint);
        }
        return text.substring(0, end) + ELLIPSIS;
    }

    private static int utf8Length(String text) {
        int bytes = 0;
        for (int index = 0; index < text.length(); index += Character.charCount(text.codePointAt(index))) {
            bytes += utf8Length(text.codePointAt(index));
        }
        return bytes;
    }

    private static int utf8Length(int codePoint) {
        if (codePoint < 0x80) {
            return 1;
        }
        if (codePoint < 0x800) {
            return 2;
        }
        return codePoint < 0x10000 ? 3 : 4;
    }

    /**
     * Whether a JDBC URL, in the form {@code DatabaseMetaData.getURL()} reports it, belongs to a database
     * that lives in the memory of the process and is gone when the process ends. The in-memory URLs of
     * H2, HSQLDB, Derby and SQLite are recognised; every other URL, and no URL at all, counts as a
     * database that keeps its data.
     */
    public static boolean isInMemoryUrl(String url) {
        if (url == null) {
            return false;
        }
        // H2 and Derby take these words in lower case only; HSQLDB accepts "MEM" as well.
        if (url.startsWith("jdbc:h2:mem:") || url.startsWith("jdbc:derby:memory:")
                || url.regionMatches(true, 0, HSQLDB_IN_MEMORY, 0, HSQLDB_IN_MEMORY.length())) {
            return true;
        }
        if (!url.startsWith(SQLITE)) {
            return false;
        }
        // SQLite: no file name, the name ":memory:", or a "file:" URI that says so in its parameters.
        String name = url.substring(SQLITE.length());
        int parameters = name.indexOf('?');
        String file = parameters < 0 ? name : name.substring(0, parameters);
        if (file.isEmpty() || file.equals(":memory:") || file.equals("file::memory:")) {
            return true;
        }
        return file.startsWith("file:") && parameters >= 0
                && List.of(name.substring(parameters + 1).split("&")).contains("mode=memory");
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
