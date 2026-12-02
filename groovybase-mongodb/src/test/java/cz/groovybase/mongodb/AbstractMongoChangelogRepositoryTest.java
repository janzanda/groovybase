package cz.groovybase.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.mongodb.client.MongoDatabase;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ExecutionStatus;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptType;

/** The cases of the JDBC changelog test that make sense for a document store. */
@Timeout(120)
abstract class AbstractMongoChangelogRepositoryTest {

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private MongoDatabase database;

    private MongoChangelogRepository repository;

    protected abstract MongoDatabase database();

    @BeforeEach
    void setUp() {
        this.database = database();
        this.repository = new MongoChangelogRepository(this.database, "GB_CHANGELOG");
        this.repository.ensureTable();
    }

    private static MigrationScript script(String fileName, String content) {
        return MigrationScript.of(fileName, "test:" + fileName, content, false);
    }

    @Test
    void neverJoinsATransaction() {
        assertThat(this.repository.joinsScriptTransaction()).isFalse();
    }

    @Test
    void emptyCollectionHasNoEntries() {
        assertThat(this.repository.findAll()).isEmpty();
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
    void recordingAgainReplacesTheEntryAndCountsExecutions() {
        MigrationScript broken = script("load.groovy", "throw new RuntimeException()");
        MigrationScript fixed = script("load.groovy", "println 'ok'");
        ChangelogEntry success = ChangelogEntry.success(fixed, NOW.plusSeconds(60), 9, "other");

        this.repository.recordInNewTransaction(ChangelogEntry.failure(broken, NOW, 3, "first attempt", "host"));
        this.repository.recordInNewTransaction(ChangelogEntry.failure(broken, NOW, 3, "second attempt", "host"));
        // The same identity with another type, description and file name: the record takes them all over.
        this.repository.record(new ChangelogEntry(success.scriptId(), ScriptType.REPEATABLE, "load-fixed",
                "moved/load-fixed.groovy", success.checksum(), success.status(), success.executedAt(),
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
    void longErrorMessageIsCut() {
        this.repository.recordInNewTransaction(
                ChangelogEntry.failure(script("e.groovy", "x"), NOW, 1, "x".repeat(5000), "host"));

        assertThat(this.repository.findAll().get("P:e.groovy").errorMessage()).hasSize(ChangelogEntry.MAX_ERROR_LENGTH)
                .endsWith("...");
    }

    @Test
    void anotherRepositoryOnTheSameCollectionSeesTheEntries() {
        this.repository.recordInNewTransaction(ChangelogEntry.success(script("a.groovy", "a"), NOW, 5, "host"));

        assertThat(new MongoChangelogRepository(this.database, "GB_CHANGELOG").findAll()).containsOnlyKeys("P:a.groovy");
        assertThat(new MongoChangelogRepository(this.database, "other.changelog").findAll()).isEmpty();
    }

    @Test
    void rejectsCollectionNamesMongoDbDoesNotAccept() {
        assertThatIllegalArgumentException().isThrownBy(() -> new MongoChangelogRepository(this.database, ""));
        assertThatIllegalArgumentException().isThrownBy(() -> new MongoChangelogRepository(this.database, "a$b"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new MongoChangelogRepository(this.database, "system.users"));
    }
}
