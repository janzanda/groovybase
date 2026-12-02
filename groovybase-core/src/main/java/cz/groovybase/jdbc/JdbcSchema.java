package cz.groovybase.jdbc;

import java.util.List;

import cz.groovybase.Internal;

/**
 * The tables of the JDBC changelog and lock, for every {@link DatabasePlatform}.
 *
 * <p>This class is the single source of the DDL: groovybase executes {@link #changelogTable} and
 * {@link #lockTable} when it creates the tables itself, and the {@code schema-<platform>.sql} scripts
 * shipped next to this class are the output of {@link #script} for the default table names (a test
 * keeps them identical).
 */
@Internal
public final class JdbcSchema {

    /** Default name of the changelog table. */
    public static final String DEFAULT_CHANGELOG_TABLE = "GB_CHANGELOG";

    /** Default name of the lock table. */
    public static final String DEFAULT_LOCK_TABLE = "GB_LOCK";

    /**
     * Width of the column of the error message, in characters. It is the length an entry of the changelog
     * cuts its message to ({@link cz.groovybase.changelog.ChangelogEntry#MAX_ERROR_LENGTH}). The number
     * is written out here so that this package does not need the one that builds on it; a test keeps the
     * two the same.
     */
    private static final int ERROR_MESSAGE_LENGTH = 2000;

    private JdbcSchema() {
    }

    /** {@code CREATE TABLE} statement of the changelog table, on one line and without a terminator. */
    public static String changelogTable(DatabasePlatform platform, String table) {
        return createTable(table, changelogColumns(platform, table), ", ", "");
    }

    /** {@code CREATE TABLE} statement of the lock table, on one line and without a terminator. */
    public static String lockTable(DatabasePlatform platform, String table) {
        return createTable(table, lockColumns(platform, table), ", ", "");
    }

    /** Statement that inserts the single row of the lock table. */
    public static String lockRow(String table) {
        return "INSERT INTO " + JdbcTables.requireValidName(table) + " (ID) VALUES (1)";
    }

    /** Class path location of the schema script for the default table names. */
    public static String scriptLocation(DatabasePlatform platform) {
        return "cz/groovybase/jdbc/schema-" + platform.id() + ".sql";
    }

    /**
     * A complete, commented SQL script that creates both tables and the row of the lock table. Useful
     * when the tables are created by a schema migration tool or by hand instead of by groovybase.
     */
    public static String script(DatabasePlatform platform, String changelogTable, String lockTable) {
        StringBuilder script = new StringBuilder();
        script.append("-- groovybase tables for ").append(platform.displayName()).append('\n');
        script.append("--\n");
        script.append("-- groovybase creates these tables by itself on its first run. Use this script when they have to\n");
        script.append("-- exist beforehand, for example because the database user of the application must not run DDL.\n");
        script.append("-- The table names are the defaults of groovybase.table and groovybase.lock-table.\n");
        if (!platform.verified()) {
            script.append("--\n");
            script.append("-- NOTE: the column types follow the documentation of the database. The test suite of groovybase\n");
            script.append("-- does not run against ").append(platform.displayName()).append(" yet.\n");
        }
        script.append('\n');
        script.append(createTable(changelogTable, changelogColumns(platform, changelogTable), ",\n", "    "));
        script.append(";\n\n");
        script.append(createTable(lockTable, lockColumns(platform, lockTable), ",\n", "    "));
        script.append(";\n\n");
        script.append(lockRow(lockTable)).append(";\n");
        return script.toString();
    }

    private static List<String> changelogColumns(DatabasePlatform platform, String table) {
        return List.of(
                "SCRIPT_ID " + platform.varchar(200) + " NOT NULL",
                "SCRIPT_TYPE " + platform.varchar(10) + " NOT NULL",
                "DESCRIPTION " + platform.varchar(200) + " NOT NULL",
                "FILE_NAME " + platform.varchar(255) + " NOT NULL",
                "CHECKSUM " + platform.varchar(64) + " NOT NULL",
                "STATUS " + platform.varchar(10) + " NOT NULL",
                "EXECUTED_AT " + platform.timestamp() + " NOT NULL",
                "DURATION_MS " + platform.bigint() + " NOT NULL",
                "ERROR_MESSAGE " + platform.varchar(ERROR_MESSAGE_LENGTH),
                "EXECUTED_BY " + platform.varchar(255) + " NOT NULL",
                "EXEC_COUNT " + platform.integer() + " NOT NULL",
                "CONSTRAINT PK_" + JdbcTables.simpleName(table) + " PRIMARY KEY (SCRIPT_ID)");
    }

    private static List<String> lockColumns(DatabasePlatform platform, String table) {
        return List.of(
                "ID " + platform.integer() + " NOT NULL",
                "LOCKED_BY " + platform.varchar(255),
                "LOCKED_AT " + platform.bigint(),
                "EXPIRES_AT " + platform.bigint(),
                "CONSTRAINT PK_" + JdbcTables.simpleName(table) + " PRIMARY KEY (ID)");
    }

    private static String createTable(String table, List<String> columns, String separator, String indent) {
        JdbcTables.requireValidName(table);
        boolean multiline = !indent.isEmpty();
        StringBuilder ddl = new StringBuilder("CREATE TABLE ").append(table).append(" (");
        if (multiline) {
            ddl.append('\n');
        }
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                ddl.append(separator);
            }
            ddl.append(indent).append(columns.get(i));
        }
        if (multiline) {
            ddl.append('\n');
        }
        return ddl.append(')').toString();
    }
}
