package cz.groovybase.changelog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptType;
import cz.groovybase.testsupport.CapturedLog;
import cz.groovybase.testsupport.TestDatabases;

abstract class AbstractJdbcChangelogRepositoryTest {

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private DataSource dataSource;

    private String table;

    private JdbcChangelogRepository repository;

    protected abstract DataSource dataSource();

    /** A schema of the database that tables can be created in, for the schema-qualified table name. */
    protected String schema() {
        return "PUBLIC";
    }

    /** Whether {@link #dataSource()} is a database that lives in memory only. */
    protected boolean inMemory() {
        return false;
    }

    @BeforeEach
    void setUp() {
        this.dataSource = dataSource();
        this.table = TestDatabases.uniqueName("GB_CL");
        this.repository = new JdbcChangelogRepository(this.dataSource, this.table);
        this.repository.ensureTable();
    }

    private static MigrationScript script(String fileName, String content) {
        return MigrationScript.of(fileName, "test:" + fileName, content, false);
    }

    @Test
    void emptyTableHasNoEntries() {
        assertThat(this.repository.findAll()).isEmpty();
    }

    @Test
    void ensureTableCanBeCalledAgain() {
        this.repository.recordInNewTransaction(ChangelogEntry.success(script("a.groovy", "a"), NOW, 5, "host"));

        this.repository.ensureTable();
        new JdbcChangelogRepository(this.dataSource, this.table).ensureTable();

        assertThat(this.repository.findAll()).hasSize(1);
    }

    @Test
    void ensureTableWarnsOnlyAboutAnInMemoryDatabase() {
        String fresh = TestDatabases.uniqueName("GB_CL");
        try (CapturedLog log = new CapturedLog(JdbcChangelogRepository.class)) {
            JdbcChangelogRepository other = new JdbcChangelogRepository(this.dataSource, fresh);
            other.ensureTable();
            assertThat(log.warningsAbout(fresh)).hasSize(inMemory() ? 1 : 0);

            // The table exists now; where it is has not changed.
            other.ensureTable();
            assertThat(log.warningsAbout(fresh)).hasSize(inMemory() ? 2 : 0);
            assertThat(log.warningsAbout(fresh)).allSatisfy(warning -> assertThat(warning)
                    .contains("The changelog table " + fresh + " is in an in-memory").contains("every script runs again"));
        }
    }

    @Test
    void storesAndReadsAllFields() {
        MigrationScript once = script("1.0/init-roles.groovy", "println 1");
        MigrationScript repeatable = MigrationScript.of("common/refresh.groovy", "test:b", "println 2", true);

        this.repository.recordInNewTransaction(ChangelogEntry.success(once, NOW, 42, "host-a/1"));
        this.repository
                .recordInNewTransaction(ChangelogEntry.failure(repeatable, NOW.plusSeconds(1), 7, "boom", "host-b/2"));

        Map<String, ChangelogEntry> entries = this.repository.findAll();
        assertThat(entries).containsOnlyKeys("P:1.0/init-roles.groovy", "P:common/refresh.groovy");
        assertThat(entries.get("P:1.0/init-roles.groovy")).isEqualTo(new ChangelogEntry("P:1.0/init-roles.groovy",
                ScriptType.VERSIONED, "init-roles", "1.0/init-roles.groovy", once.checksum(), ExecutionStatus.SUCCESS,
                NOW, 42, null, "host-a/1", 1));
        assertThat(entries.get("P:common/refresh.groovy")).isEqualTo(new ChangelogEntry("P:common/refresh.groovy",
                ScriptType.REPEATABLE, "refresh", "common/refresh.groovy", repeatable.checksum(),
                ExecutionStatus.FAILED, NOW.plusSeconds(1), 7, "boom", "host-b/2", 1));
    }

    @Test
    void findsTheEntryOfOneScript() {
        MigrationScript first = script("1.0/first.groovy", "a");
        MigrationScript second = script("1.0/second.groovy", "b");
        this.repository.recordInNewTransaction(ChangelogEntry.success(first, NOW, 5, "host"));
        this.repository.recordInNewTransaction(ChangelogEntry.failure(second, NOW, 7, "boom", "host"));

        assertThat(this.repository.find(second.id())).hasValue(this.repository.findAll().get(second.id()));
        assertThat(this.repository.find(second.id()).orElseThrow().status()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(this.repository.find(first.id()).orElseThrow().checksum()).isEqualTo(first.checksum());
        assertThat(this.repository.find("P:1.0/never-executed.groovy")).isEmpty();
    }

    @Test
    void storesAndReadsAScriptWithTheLongestPath() {
        String path = "release-10/" + "d/".repeat(84) + "init.groovy";
        assertThat(path).hasSize(MigrationScript.MAX_PATH_LENGTH);
        MigrationScript once = script(path, "println 1");

        this.repository.recordInNewTransaction(ChangelogEntry.success(once, NOW, 42, "host-a/1"));
        this.repository.recordInNewTransaction(ChangelogEntry.success(once, NOW, 43, "host-a/1"));

        Map<String, ChangelogEntry> entries = this.repository.findAll();
        assertThat(entries).containsOnlyKeys("P:" + path);
        assertThat(entries.get("P:" + path)).isEqualTo(new ChangelogEntry("P:" + path, ScriptType.VERSIONED, "init",
                path, once.checksum(), ExecutionStatus.SUCCESS, NOW, 43, null, "host-a/1", 2));
    }

    @Test
    void recordingAgainReplacesTheEntryAndCountsExecutions() {
        MigrationScript broken = script("load.groovy", "throw new RuntimeException()");
        MigrationScript fixed = script("load.groovy", "println 'ok'");
        ChangelogEntry success = ChangelogEntry.success(fixed, NOW.plusSeconds(60), 9, "other");

        this.repository.recordInNewTransaction(ChangelogEntry.failure(broken, NOW, 3, "first attempt", "host"));
        this.repository.recordInNewTransaction(ChangelogEntry.failure(broken, NOW, 3, "second attempt", "host"));
        // The same identity with another type, description and file name: the record takes them all over.
        this.repository.recordInNewTransaction(new ChangelogEntry(success.scriptId(), ScriptType.REPEATABLE,
                "load-fixed", "moved/load-fixed.groovy", success.checksum(), success.status(), success.executedAt(),
                success.durationMs(), null, success.executedBy(), 1));

        Map<String, ChangelogEntry> entries = this.repository.findAll();
        assertThat(entries).containsOnlyKeys("P:load.groovy");
        ChangelogEntry entry = entries.get("P:load.groovy");
        assertThat(entry.status()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(entry.errorMessage()).isNull();
        assertThat(entry.execCount()).isEqualTo(3);
        assertThat(entry.type()).isEqualTo(ScriptType.REPEATABLE);
        assertThat(entry.fileName()).isEqualTo("moved/load-fixed.groovy");
        assertThat(entry.description()).isEqualTo("load-fixed");
        assertThat(entry.checksum()).isEqualTo(fixed.checksum());
        assertThat(entry.executedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(entry.executedBy()).isEqualTo("other");
    }

    @Test
    void deletesTheEntriesItIsGivenAndNoOthers() {
        for (String name : List.of("a.groovy", "b.groovy", "c.groovy")) {
            this.repository.recordInNewTransaction(ChangelogEntry.success(script(name, name), NOW, 5, "host"));
        }

        this.repository.delete(List.of("P:a.groovy", "P:c.groovy", "P:never-recorded.groovy"));
        this.repository.delete(List.of());

        assertThat(this.repository.findAll()).containsOnlyKeys("P:b.groovy");
    }

    @Test
    void recordJoinsTheCallersTransaction() {
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(this.dataSource));
        MigrationScript script = script("tx.groovy", "x");

        tx.executeWithoutResult(status -> {
            this.repository.record(ChangelogEntry.success(script, NOW, 1, "host"));
            status.setRollbackOnly();
        });
        assertThat(this.repository.findAll()).isEmpty();

        tx.executeWithoutResult(status -> this.repository.record(ChangelogEntry.success(script, NOW, 1, "host")));
        assertThat(this.repository.findAll()).containsOnlyKeys("P:tx.groovy");
    }

    @Test
    void longErrorMessageIsCut() {
        String message = "x".repeat(5000);

        this.repository
                .recordInNewTransaction(ChangelogEntry.failure(script("e.groovy", "x"), NOW, 1, message, "host"));

        String stored = this.repository.findAll().get("P:e.groovy").errorMessage();
        assertThat(stored).hasSize(ChangelogEntry.MAX_ERROR_LENGTH).endsWith("...");
    }

    @Test
    void longErrorMessageOfCharactersThatTakeThreeBytesIsStoredWithTheSameNumberOfCharacters() {
        String message = "\u20AC".repeat(5000);

        this.repository
                .recordInNewTransaction(ChangelogEntry.failure(script("e.groovy", "x"), NOW, 1, message, "host"));

        String stored = this.repository.findAll().get("P:e.groovy").errorMessage();
        assertThat(stored).isEqualTo("\u20AC".repeat(ChangelogEntry.MAX_ERROR_LENGTH - 3) + "...");
    }

    @Test
    void missingErrorMessageIsStillRecordedAsFailure() {
        this.repository
                .recordInNewTransaction(ChangelogEntry.failure(script("e.groovy", "x"), NOW, 1, null, "host"));

        assertThat(this.repository.findAll().get("P:e.groovy").errorMessage()).isEqualTo("(no message)");
    }

    @Test
    void schemaQualifiedTableNameWorks() {
        String qualified = schema() + "." + TestDatabases.uniqueName("GB_CL_Q");
        JdbcChangelogRepository qualifiedRepository = new JdbcChangelogRepository(this.dataSource, qualified);

        qualifiedRepository.ensureTable();
        qualifiedRepository.recordInNewTransaction(ChangelogEntry.success(script("a.groovy", "a"), NOW, 1, "h"));

        assertThat(qualifiedRepository.findAll()).containsOnlyKeys("P:a.groovy");
        assertThat(new JdbcTemplate(this.dataSource).queryForObject("SELECT COUNT(*) FROM " + qualified,
                Integer.class)).isEqualTo(1);
    }

    @Test
    void concurrentTableCreationIsTolerated() throws Exception {
        String shared = TestDatabases.uniqueName("GB_CL_RACE");
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                tasks.add(() -> {
                    new JdbcChangelogRepository(this.dataSource, shared).ensureTable();
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        }
        finally {
            pool.shutdownNow();
        }
        assertThat(new JdbcChangelogRepository(this.dataSource, shared).findAll()).isEmpty();
    }

    @Test
    void rejectsTableNameThatIsNotAnIdentifier() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new JdbcChangelogRepository(this.dataSource, "GB_CHANGELOG; DROP TABLE X"));
        assertThatIllegalArgumentException().isThrownBy(() -> new JdbcChangelogRepository(this.dataSource, ""));
        assertThatIllegalArgumentException().isThrownBy(() -> new JdbcChangelogRepository(this.dataSource, "a.b.c"));
    }
}
