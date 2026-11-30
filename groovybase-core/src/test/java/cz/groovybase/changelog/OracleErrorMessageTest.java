package cz.groovybase.changelog;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.time.Instant;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import cz.groovybase.jdbc.JdbcTables;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.testsupport.TestDatabases;

/**
 * The error message of a failed script when the driver reports Oracle Database. The test suite does
 * not run against Oracle: the table is in H2 and only the product name is Oracle's, so this shows what
 * groovybase sends, not what Oracle accepts.
 */
class OracleErrorMessageTest {

    private static final MigrationScript SCRIPT = MigrationScript.of("a.groovy", "test:a.groovy", "x", false);

    private JdbcChangelogRepository repository;

    @BeforeEach
    void setUp() {
        DataSource dataSource = TestDatabases.h2();
        String table = TestDatabases.uniqueName("GB_CL");
        new JdbcChangelogRepository(dataSource, table).ensureTable();
        JdbcTemplate reportsOracle = new JdbcTemplate(dataSource) {

            @Override
            public <T> T execute(ConnectionCallback<T> action) {
                try {
                    return action.doInConnection(connectionOf("Oracle"));
                }
                catch (java.sql.SQLException ex) {
                    throw new IllegalStateException(ex);
                }
            }
        };
        this.repository = new JdbcChangelogRepository(reportsOracle, JdbcTables.newBookkeepingTransactions(dataSource),
                table);
    }

    /** A connection that answers nothing but the name of the database product. */
    private static Connection connectionOf(String productName) {
        ClassLoader loader = OracleErrorMessageTest.class.getClassLoader();
        DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(loader,
                new Class<?>[] { DatabaseMetaData.class },
                (proxy, method, arguments) -> method.getName().equals("getDatabaseProductName") ? productName : null);
        return (Connection) Proxy.newProxyInstance(loader, new Class<?>[] { Connection.class },
                (proxy, method, arguments) -> method.getName().equals("getMetaData") ? metaData : null);
    }

    private String storedErrorMessageOf(String errorMessage) {
        this.repository.recordInNewTransaction(ChangelogEntry.failure(SCRIPT, Instant.now(), 1, errorMessage, "host"));
        return this.repository.findAll().get("P:a.groovy").errorMessage();
    }

    @Test
    void messageThatWouldTakeMoreThanFourThousandBytesIsCutToThem() {
        String stored = storedErrorMessageOf("\u20AC".repeat(3000));

        assertThat(stored).isEqualTo("\u20AC".repeat(1332) + "...");
        assertThat(stored.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(4000);
    }

    @Test
    void messageOfTwoThousandCharactersThatFitFourThousandBytesIsStoredWhole() {
        String stored = storedErrorMessageOf("\u0159".repeat(3000));

        assertThat(stored).isEqualTo("\u0159".repeat(ChangelogEntry.MAX_ERROR_LENGTH - 3) + "...");
        assertThat(stored.getBytes(StandardCharsets.UTF_8)).hasSize(3997);
    }
}
