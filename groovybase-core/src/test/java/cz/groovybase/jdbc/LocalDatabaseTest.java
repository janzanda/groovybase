package cz.groovybase.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;

import cz.groovybase.GroovyBaseException;
import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.JdbcChangelogRepository;
import cz.groovybase.jdbc.LocalDatabase.Engine;
import cz.groovybase.lock.JdbcMigrationLock;
import cz.groovybase.lock.LockHandle;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.testsupport.TestDatabases;

@Timeout(60)
class LocalDatabaseTest {

    /** Hides the classes of the given packages, as if their jar were not on the class path. */
    private static ClassLoader without(String... packagePrefixes) {
        return new ClassLoader(LocalDatabaseTest.class.getClassLoader()) {

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                for (String prefix : packagePrefixes) {
                    if (name.startsWith(prefix)) {
                        throw new ClassNotFoundException(name);
                    }
                }
                return super.loadClass(name, resolve);
            }
        };
    }

    @Test
    void prefersH2AndFallsBackToSqlite() {
        assertThat(LocalDatabase.detect(getClass().getClassLoader())).isEqualTo(Engine.H2);
        assertThat(LocalDatabase.detect(without("org.h2."))).isEqualTo(Engine.SQLITE);
        assertThat(LocalDatabase.detect(without("org.h2.", "org.sqlite."))).isNull();
    }

    @ParameterizedTest
    @EnumSource(Engine.class)
    void createsTheDirectoryAndKeepsChangelogAndLockInOneFile(Engine engine) {
        Path directory = TestDatabases.temporaryDirectory("local-" + engine).resolve("nested/store");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        DataSource dataSource = LocalDatabase.open(engine, directory);
        JdbcChangelogRepository changelog = new JdbcChangelogRepository(dataSource, "GB_CHANGELOG", false);
        changelog.ensureTable();
        changelog.recordInNewTransaction(
                ChangelogEntry.success(MigrationScript.of("a.groovy", "test:a.groovy", "a", false), now, 3, "host"));
        try (LockHandle handle = new JdbcMigrationLock(dataSource, "GB_LOCK", "owner", Duration.ofSeconds(30))
                .acquire(Duration.ofSeconds(5))) {
            assertThat(handle.isValid()).isTrue();
        }

        assertThat(LocalDatabase.file(engine, directory)).isRegularFile().hasParent(directory.toAbsolutePath());
        assertThat(directory).isDirectoryNotContaining("glob:**.trace.db");
        assertThat(DatabasePlatform.detect(new JdbcTemplate(dataSource)).name()).isEqualTo(engine.name());
        // What a restarted application sees: a new data source on the same directory.
        JdbcChangelogRepository reopened = new JdbcChangelogRepository(LocalDatabase.open(engine, directory),
                "GB_CHANGELOG", false);
        assertThat(reopened.joinsScriptTransaction()).isFalse();
        assertThat(reopened.findAll()).containsOnlyKeys("P:a.groovy");
        assertThat(reopened.findAll().get("P:a.groovy").executedAt()).isEqualTo(now);
    }

    @ParameterizedTest
    @EnumSource(Engine.class)
    void directoryNameMustBeUsableInAJdbcUrl(Engine engine) {
        Path directory = TestDatabases.temporaryDirectory("local-bad").resolve("a;b");

        assertThatExceptionOfType(GroovyBaseException.class).isThrownBy(() -> LocalDatabase.open(engine, directory))
                .withMessageContaining("must not contain");
    }

    @Test
    void directoryThatCannotBeCreatedIsReported() throws Exception {
        Path file = Files.createFile(TestDatabases.temporaryDirectory("local-file").resolve("occupied"));

        assertThatExceptionOfType(GroovyBaseException.class)
                .isThrownBy(() -> LocalDatabase.open(Engine.H2, file.resolve("store")))
                .withMessageContaining("Cannot create the directory");
    }
}
