package cz.groovybase.jdbc;

import java.util.Locale;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;

import cz.groovybase.Internal;

/**
 * The databases groovybase knows the column types of.
 *
 * <p>The changelog and the lock use four column types only. Their names are the one thing that is not
 * portable: Oracle has no {@code BIGINT}, {@code TIMESTAMP} is something else in SQL Server and loses
 * its fraction of a second in MySQL. A database that is not recognised gets the standard SQL names
 * ({@link #GENERIC}).
 */
@Internal
public enum DatabasePlatform {

    /** Standard SQL type names, used for every database that is not recognised. */
    GENERIC("generic", "standard SQL", true, "VARCHAR(%d)", "TIMESTAMP", "BIGINT", "INTEGER", null),

    POSTGRESQL("postgresql", "PostgreSQL", true, "VARCHAR(%d)", "TIMESTAMP", "BIGINT", "INTEGER", null),

    H2("h2", "H2", true, "VARCHAR(%d)", "TIMESTAMP", "BIGINT", "INTEGER", null),

    HSQLDB("hsqldb", "HSQLDB", true, "VARCHAR(%d)", "TIMESTAMP", "BIGINT", "INTEGER", null),

    /**
     * {@code DATETIME(6)} instead of {@code TIMESTAMP}, which stores whole seconds only. The current
     * time comes from a function, because {@code CURRENT_TIMESTAMP} read through JDBC is interpreted in
     * the time zone of the JVM, not of the server.
     */
    MYSQL("mysql", "MySQL", true, "VARCHAR(%d)", "DATETIME(6)", "BIGINT", "INT",
            "SELECT ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000)"),

    MARIADB("mariadb", "MariaDB", true, "VARCHAR(%d)", "DATETIME(6)", "BIGINT", "INT",
            "SELECT ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000)"),

    /** {@code CURRENT_TIMESTAMP} read through JDBC is off by the time zone offset of the JVM, hence the function. */
    SQLITE("sqlite", "SQLite", true, "VARCHAR(%d)", "TIMESTAMP", "BIGINT", "INTEGER",
            "SELECT CAST(ROUND((julianday('now') - 2440587.5) * 86400000) AS INTEGER)"),

    /**
     * Oracle has no {@code BIGINT}; lengths are given in characters, not in bytes. The current time is
     * computed in UTC by the database, in whole seconds, so that it does not depend on the time zone
     * of the session or of the JVM.
     */
    ORACLE("oracle", "Oracle Database", false, "VARCHAR2(%d CHAR)", "TIMESTAMP(6)", "NUMBER(38)", "NUMBER(38)",
            "SELECT ROUND((CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS DATE) - DATE '1970-01-01') * 86400000) FROM DUAL"),

    /**
     * {@code TIMESTAMP} is a row version in SQL Server, not a point in time. {@code CURRENT_TIMESTAMP}
     * is a {@code datetime} in the local time of the server without a time zone, hence the function,
     * which is in UTC ({@code DATEDIFF_BIG} needs SQL Server 2016 or later).
     */
    SQLSERVER("sqlserver", "Microsoft SQL Server", false, "NVARCHAR(%d)", "DATETIME2", "BIGINT", "INT",
            "SELECT DATEDIFF_BIG(ms, '1970-01-01', SYSUTCDATETIME())"),

    DB2("db2", "IBM Db2", false, "VARCHAR(%d)", "TIMESTAMP", "BIGINT", "INTEGER", null);

    private final String id;

    private final String displayName;

    private final boolean verified;

    private final String varchar;

    private final String timestamp;

    private final String bigint;

    private final String integer;

    private final String currentTimeMillisQuery;

    DatabasePlatform(String id, String displayName, boolean verified, String varchar, String timestamp,
            String bigint, String integer, String currentTimeMillisQuery) {
        this.id = id;
        this.displayName = displayName;
        this.verified = verified;
        this.varchar = varchar;
        this.timestamp = timestamp;
        this.bigint = bigint;
        this.integer = integer;
        this.currentTimeMillisQuery = currentTimeMillisQuery;
    }

    /** Short name, used in the names of the schema scripts ({@code schema-<id>.sql}). */
    public String id() {
        return this.id;
    }

    /** Name of the database for messages and documentation. */
    public String displayName() {
        return this.displayName;
    }

    /**
     * Whether the test suite of groovybase runs against this database. For the others the column types
     * were taken from the documentation of the vendor.
     */
    public boolean verified() {
        return this.verified;
    }

    /** Type of a text column that holds up to {@code length} characters. */
    public String varchar(int length) {
        return String.format(Locale.ROOT, this.varchar, length);
    }

    /** Type of a column that holds a date and time without a time zone. */
    public String timestamp() {
        return this.timestamp;
    }

    /** Type of a column that holds a Java {@code long}. */
    public String bigint() {
        return this.bigint;
    }

    /** Type of a column that holds a Java {@code int}. */
    public String integer() {
        return this.integer;
    }

    /**
     * The most bytes a text column of this database holds whatever its declared length, or 0 if the
     * declared length is the only limit. A {@code VARCHAR2} column of Oracle holds 4000 bytes (with
     * {@code MAX_STRING_SIZE=STANDARD}, the default), also when its length is declared in characters:
     * 2000 characters of three bytes each do not fit a {@code VARCHAR2(2000 CHAR)} column.
     */
    public int maxVarcharBytes() {
        return this == ORACLE ? 4000 : 0;
    }

    /**
     * A query for the current time of the database in epoch milliseconds, or {@code null} if reading
     * {@code CURRENT_TIMESTAMP} through JDBC yields the right instant on this database.
     */
    public String currentTimeMillisQuery() {
        return this.currentTimeMillisQuery;
    }

    /**
     * The platform for a product name as reported by {@code DatabaseMetaData.getDatabaseProductName()}.
     * Unknown names (and {@code null}) map to {@link #GENERIC}.
     */
    public static DatabasePlatform fromProductName(String productName) {
        if (productName == null) {
            return GENERIC;
        }
        String name = productName.trim().toLowerCase(Locale.ROOT);
        if (name.contains("postgresql")) {
            return POSTGRESQL;
        }
        if (name.equals("h2")) {
            return H2;
        }
        if (name.startsWith("hsql")) {
            return HSQLDB;
        }
        if (name.contains("mariadb")) {
            return MARIADB;
        }
        if (name.contains("mysql")) {
            return MYSQL;
        }
        if (name.contains("sqlite")) {
            return SQLITE;
        }
        if (name.startsWith("oracle")) {
            return ORACLE;
        }
        if (name.contains("microsoft sql server")) {
            return SQLSERVER;
        }
        if (name.startsWith("db2")) {
            return DB2;
        }
        return GENERIC;
    }

    /** The platform of the database the given JDBC operations talk to. */
    public static DatabasePlatform detect(JdbcOperations jdbc) {
        return fromProductName(jdbc.execute(
                (ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName()));
    }
}
