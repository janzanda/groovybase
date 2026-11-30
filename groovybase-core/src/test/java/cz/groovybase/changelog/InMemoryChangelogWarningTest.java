package cz.groovybase.changelog;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import cz.groovybase.jdbc.JdbcTables;
import cz.groovybase.jdbc.LocalDatabase;
import cz.groovybase.testsupport.CapturedLog;
import cz.groovybase.testsupport.TestDatabases;

/** The warning about a changelog in an in-memory database, for the cases the database tests do not reach. */
class InMemoryChangelogWarningTest {

    @Test
    void h2FileOfTheLocalStoreIsNotWarnedAbout() {
        DataSource dataSource = LocalDatabase.open(LocalDatabase.Engine.H2,
                TestDatabases.temporaryDirectory("in-memory-warning"));
        String table = TestDatabases.uniqueName("GB_CL");

        try (CapturedLog log = new CapturedLog(JdbcChangelogRepository.class)) {
            new JdbcChangelogRepository(dataSource, table, false).ensureTable();

            assertThat(log.warningsAbout(table)).isEmpty();
        }
    }

    @Test
    void sqliteInMemoryDatabaseIsWarnedAbout() throws SQLException {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:sqlite:file:" + TestDatabases.uniqueName("gbmem") + "?mode=memory&cache=shared");
        String table = TestDatabases.uniqueName("GB_CL");

        // A shared in-memory SQLite database exists as long as one connection to it is open.
        try (Connection keepAlive = dataSource.getConnection();
                CapturedLog log = new CapturedLog(JdbcChangelogRepository.class)) {
            JdbcChangelogRepository repository = new JdbcChangelogRepository(dataSource, table);
            repository.ensureTable();

            assertThat(repository.findAll()).isEmpty();
            assertThat(log.warningsAbout(table)).singleElement().asString().contains("in an in-memory database (SQLite)");
        }
    }

    @Test
    void failingMetadataLookupNeitherWarnsNorFails() {
        DataSource dataSource = TestDatabases.h2();
        String table = TestDatabases.uniqueName("GB_CL");
        new JdbcChangelogRepository(dataSource, table).ensureTable();
        JdbcTemplate noMetadata = new JdbcTemplate(dataSource) {
            @Override
            public <T> T execute(ConnectionCallback<T> action) {
                throw new DataAccessResourceFailureException("no metadata");
            }
        };

        try (CapturedLog log = new CapturedLog(JdbcChangelogRepository.class)) {
            JdbcChangelogRepository repository = new JdbcChangelogRepository(noMetadata,
                    JdbcTables.newBookkeepingTransactions(dataSource), table);
            repository.ensureTable();

            assertThat(repository.findAll()).isEmpty();
            assertThat(log.warningsAbout(table)).isEmpty();
        }
    }

    @Test
    void missingMetadataNeitherWarnsNorFails() {
        DataSource dataSource = TestDatabases.h2();
        String table = TestDatabases.uniqueName("GB_CL");
        new JdbcChangelogRepository(dataSource, table).ensureTable();
        JdbcTemplate noAnswer = new JdbcTemplate(dataSource) {
            @Override
            public <T> T execute(ConnectionCallback<T> action) {
                return null;
            }
        };

        try (CapturedLog log = new CapturedLog(JdbcChangelogRepository.class)) {
            new JdbcChangelogRepository(noAnswer, JdbcTables.newBookkeepingTransactions(dataSource), table)
                    .ensureTable();

            assertThat(log.warningsAbout(table)).isEmpty();
        }
    }
}
