package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ExecutionStatus;
import cz.groovybase.changelog.JdbcChangelogRepository;
import cz.groovybase.jdbc.LocalDatabase;
import cz.groovybase.runner.MigrationPhase;

/**
 * The local store: an application without any database keeps the changelog in a file, and an
 * application with a database can be told to.
 */
@Timeout(120)
class LocalStoreIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    /** What an application without a relational database looks like to Spring Boot. */
    private static final String NO_DATA_SOURCE = "spring.autoconfigure.exclude="
            + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration";

    private static final String HOOKS = "cz.groovybase.testapp.TestHooks.forId(env.getProperty('test.id'))";

    private Path localDir;

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    @BeforeEach
    void createLocalDir() {
        try {
            Path base = Path.of("target", "test-tmp").toAbsolutePath();
            Files.createDirectories(base);
            // Not a @TempDir: H2 keeps the file open for a few seconds after the last connection.
            this.localDir = Files.createTempDirectory(base, "local-store").resolve("store");
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private String localDirProperty() {
        return "groovybase.local-dir=" + this.localDir;
    }

    /** The changelog in the local file, read the way a restarted application reads it. */
    private Map<String, ChangelogEntry> localChangelog() {
        return new JdbcChangelogRepository(LocalDatabase.open(LocalDatabase.Engine.H2, this.localDir), "GB_CHANGELOG",
                false).findAll();
    }

    private void hookScript(String fileName, String event) {
        script(fileName, HOOKS + ".record('" + event + " jdbc=' + binding.hasVariable('jdbc') + ' tx='"
                + " + binding.hasVariable('tx'))\n");
    }

    @Test
    void applicationWithoutDatabaseKeepsItsChangelogInALocalFile() {
        hookScript("one.groovy", "one");
        hookScript("two.groovy", "two");

        ConfigurableApplicationContext first = start(NO_DATA_SOURCE, localDirProperty());

        assertThat(first.getBeanNamesForType(DataSource.class)).isEmpty();
        assertThat(first.getBeanNamesForType(PlatformTransactionManager.class)).isEmpty();
        assertThat(first.getBean(GroovyBaseStore.class).type()).isEqualTo(StoreType.LOCAL);
        assertThat(state(first).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(first)).isEmpty();
        assertThat(hooks().events()).containsExactly("one jdbc=false tx=false", "two jdbc=false tx=false");
        assertThat(this.localDir.resolve("groovybase.mv.db")).isRegularFile();
        assertThat(localChangelog()).containsOnlyKeys("P:one.groovy", "P:two.groovy");
        first.close();

        // The next start finds the file and has nothing to do; a new script is the only one that runs.
        ConfigurableApplicationContext second = start(NO_DATA_SOURCE, localDirProperty());
        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(second).executed()).isZero();
        second.close();

        hookScript("three.groovy", "three");
        ConfigurableApplicationContext third = start(NO_DATA_SOURCE, localDirProperty());
        assertThat(state(third).executed()).isEqualTo(1);
        assertThat(hooks().events()).containsExactly("one jdbc=false tx=false", "two jdbc=false tx=false",
                "three jdbc=false tx=false");
        assertThat(localChangelog()).containsOnlyKeys("P:one.groovy", "P:two.groovy", "P:three.groovy");
    }

    @Test
    void failedScriptOfAnApplicationWithoutDatabaseIsRecordedAndRetried() {
        script("one.groovy", HOOKS + ".record('attempt')\nthrow new IllegalStateException('not yet')\n");

        ConfigurableApplicationContext first = start(NO_DATA_SOURCE, localDirProperty());

        assertThat(exitCodes(first)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(localChangelog().get("P:one.groovy").status()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(localChangelog().get("P:one.groovy").errorMessage()).contains("not yet");
        first.close();

        script("one.groovy", HOOKS + ".record('fixed')\n");
        ConfigurableApplicationContext second = start(NO_DATA_SOURCE, localDirProperty());

        assertThat(exitCodes(second)).isEmpty();
        assertThat(hooks().events()).containsExactly("attempt", "fixed");
        assertThat(localChangelog().get("P:one.groovy").status()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(localChangelog().get("P:one.groovy").execCount()).isEqualTo(2);
    }

    @Test
    void localStoreCanBeForcedAndScriptsStillWorkOnTheDatabaseOfTheApplication() {
        script("one.groovy", """
                import org.springframework.transaction.support.TransactionSynchronizationManager
                jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)',
                        'one tx=' + TransactionSynchronizationManager.isActualTransactionActive())
                """);
        script("two.groovy", """
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('two - must be rolled back')")
                throw new IllegalStateException('role ADMIN is missing')
                """);

        ConfigurableApplicationContext context = start("groovybase.store=local", localDirProperty());

        assertThat(context.getBean(GroovyBaseStore.class).type()).isEqualTo(StoreType.LOCAL);
        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(context)).containsExactly("one tx=true");
        assertThat(localChangelog()).containsOnlyKeys("P:one.groovy", "P:two.groovy");
        assertThat(localChangelog().get("P:one.groovy").status()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(localChangelog().get("P:two.groovy").status()).isEqualTo(ExecutionStatus.FAILED);
        // Nothing of groovybase in the database of the application.
        assertThat(new JdbcTemplate(context.getBean(DataSource.class)).queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME IN ('GB_CHANGELOG', 'GB_LOCK')",
                Integer.class)).isZero();
    }

    @Test
    void defaultStoreOfAnApplicationWithADatabaseIsItsDatabase() {
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = start(localDirProperty());

        assertThat(context.getBean(GroovyBaseStore.class).type()).isEqualTo(StoreType.JDBC);
        assertThat(changelogIds(context)).containsExactly("P:one.groovy");
        assertThat(this.localDir).doesNotExist();
    }
}
