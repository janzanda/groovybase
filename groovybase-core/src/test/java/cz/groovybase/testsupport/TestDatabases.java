package cz.groovybase.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Assumptions;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import cz.groovybase.jdbc.LocalDatabase;

/**
 * Databases the JDBC classes are verified against. The containers are started once per JVM and removed
 * by Testcontainers when the JVM exits; tests that need them are skipped without Docker.
 */
public final class TestDatabases {

    private static final AtomicInteger COUNTER = new AtomicInteger();

    private static PostgreSQLContainer<?> postgres;

    private static MySQLContainer<?> mysql;

    private static MariaDBContainer<?> mariadb;

    private static Path sqliteDirectory;

    private TestDatabases() {
    }

    /** A fresh in-memory H2 database. */
    public static DataSource h2() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:core" + COUNTER.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        return dataSource;
    }

    /** The shared PostgreSQL database; use {@link #uniqueName(String)} for table names. */
    public static synchronized DataSource postgres() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        if (postgres == null) {
            postgres = new PostgreSQLContainer<>("postgres:17-alpine");
            postgres.start();
        }
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        return dataSource;
    }

    /** The shared MySQL database (schema {@code test}); use {@link #uniqueName(String)} for table names. */
    public static synchronized DataSource mysql() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        if (mysql == null) {
            mysql = new MySQLContainer<>("mysql:8.4");
            mysql.start();
        }
        return new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
    }

    /** The shared MariaDB database (schema {@code test}); use {@link #uniqueName(String)} for table names. */
    public static synchronized DataSource mariadb() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        if (mariadb == null) {
            mariadb = new MariaDBContainer<>("mariadb:11.8");
            mariadb.start();
        }
        return new DriverManagerDataSource(mariadb.getJdbcUrl(), mariadb.getUsername(), mariadb.getPassword());
    }

    /** A fresh in-memory HSQLDB database. */
    public static DataSource hsqldb() {
        JDBCDataSource dataSource = new JDBCDataSource();
        dataSource.setUrl("jdbc:hsqldb:mem:core" + COUNTER.incrementAndGet());
        dataSource.setUser("SA");
        return dataSource;
    }

    /**
     * The shared SQLite database file, opened the way the local store of groovybase opens it; use
     * {@link #uniqueName(String)} for table names.
     */
    public static synchronized DataSource sqlite() {
        if (sqliteDirectory == null) {
            sqliteDirectory = temporaryDirectory("groovybase-sqlite");
        }
        return LocalDatabase.open(LocalDatabase.Engine.SQLITE, sqliteDirectory);
    }

    /** A new empty directory that is not removed; it lives in the temporary directory of the build. */
    public static Path temporaryDirectory(String prefix) {
        try {
            Path base = Path.of("target", "test-tmp").toAbsolutePath();
            Files.createDirectories(base);
            return Files.createTempDirectory(base, prefix);
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    public static String uniqueName(String prefix) {
        return prefix + "_" + COUNTER.incrementAndGet();
    }
}
