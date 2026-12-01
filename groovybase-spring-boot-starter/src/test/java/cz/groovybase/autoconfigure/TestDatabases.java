package cz.groovybase.autoconfigure;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assumptions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Fresh databases for the integration tests. The PostgreSQL container is started once per JVM and
 * every test gets a database of its own in it; tests that need it are skipped without Docker.
 */
final class TestDatabases {

    private static final AtomicInteger COUNTER = new AtomicInteger();

    private static PostgreSQLContainer<?> postgres;

    private TestDatabases() {
    }

    static Map<String, String> h2() {
        return Map.of("spring.datasource.url",
                "jdbc:h2:mem:it" + COUNTER.incrementAndGet() + ";DB_CLOSE_DELAY=-1", "spring.datasource.username",
                "sa");
    }

    static synchronized Map<String, String> postgres() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        if (postgres == null) {
            postgres = new PostgreSQLContainer<>("postgres:17-alpine");
            postgres.start();
        }
        String database = "it" + COUNTER.incrementAndGet();
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        catch (SQLException ex) {
            throw new IllegalStateException("Cannot create database " + database, ex);
        }
        String url = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/" + database);
        return Map.of("spring.datasource.url", url, "spring.datasource.username", postgres.getUsername(),
                "spring.datasource.password", postgres.getPassword());
    }
}
