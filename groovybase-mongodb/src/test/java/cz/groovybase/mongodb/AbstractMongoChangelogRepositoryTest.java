package cz.groovybase.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
        return MigrationScript.of(fileName, "test:" + fileName, content);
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
        MigrationScript versioned = script("V001__init-roles.groovy", "println 1");
        MigrationScript repeatable = script("R__refresh.groovy", "println 2");

        this.repository.recordInNewTransaction(ChangelogEntry.success(versioned, NOW, 42, "host-a/1"));
        this.repository
                .recordInNewTransaction(ChangelogEntry.failure(repeatable, NOW.plusSeconds(1), 7, "boom", "host-b/2"));

        Map<String, ChangelogEntry> entries = this.repository.findAll();
        assertThat(entries).containsOnlyKeys("V:1", "R:refresh");
        assertThat(entries.get("V:1")).isEqualTo(new ChangelogEntry("V:1", ScriptType.VERSIONED, "001", "init-roles",
                "V001__init-roles.groovy", versioned.checksum(), ExecutionStatus.SUCCESS, NOW, 42, null, "host-a/1",
                1));
        assertThat(entries.get("R:refresh")).isEqualTo(new ChangelogEntry("R:refresh", ScriptType.REPEATABLE, null,
                "refresh", "R__refresh.groovy", repeatable.checksum(), ExecutionStatus.FAILED, NOW.plusSeconds(1), 7,
                "boom", "host-b/2", 1));
    }

    @Test
    void storesAndReadsAScriptIdentifiedByItsPath() {
        MigrationScript once = MigrationScript.ofPath("1.0/init.groovy", "test:a", "println 1", false);
        MigrationScript repeatable = MigrationScript.ofPath("common/refresh.groovy", "test:b", "println 2", true);

        this.repository.recordInNewTransaction(ChangelogEntry.success(once, NOW, 42, "host-a/1"));
        this.repository.recordInNewTransaction(ChangelogEntry.success(repeatable, NOW, 7, "host-a/1"));

        Map<String, ChangelogEntry> entries = this.repository.findAll();
        assertThat(entries).containsOnlyKeys("P:1.0/init.groovy", "P:common/refresh.groovy");
        assertThat(entries.get("P:1.0/init.groovy")).isEqualTo(new ChangelogEntry("P:1.0/init.groovy",
                ScriptType.VERSIONED, null, "init", "1.0/init.groovy", once.checksum(), ExecutionStatus.SUCCESS, NOW,
                42, null, "host-a/1", 1));
        assertThat(entries.get("P:common/refresh.groovy").type()).isEqualTo(ScriptType.REPEATABLE);
    }

    @Test
    void recordingAgainReplacesTheEntryAndCountsExecutions() {
        MigrationScript broken = script("V2__load.groovy", "throw new RuntimeException()");
        MigrationScript fixed = script("V2__load-fixed.groovy", "println 'ok'");

        this.repository.recordInNewTransaction(ChangelogEntry.failure(broken, NOW, 3, "first attempt", "host"));
        this.repository.recordInNewTransaction(ChangelogEntry.failure(broken, NOW, 3, "second attempt", "host"));
        this.repository.record(ChangelogEntry.success(fixed, NOW.plusSeconds(60), 9, "other"));

        Map<String, ChangelogEntry> entries = this.repository.findAll();
        assertThat(entries).containsOnlyKeys("V:2");
        ChangelogEntry entry = entries.get("V:2");
        assertThat(entry.status()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(entry.errorMessage()).isNull();
        assertThat(entry.execCount()).isEqualTo(3);
        assertThat(entry.fileName()).isEqualTo("V2__load-fixed.groovy");
        assertThat(entry.description()).isEqualTo("load-fixed");
        assertThat(entry.checksum()).isEqualTo(fixed.checksum());
        assertThat(entry.executedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(entry.executedBy()).isEqualTo("other");
    }

    @Test
    void longErrorMessageIsCut() {
        this.repository.recordInNewTransaction(
                ChangelogEntry.failure(script("V4__e.groovy", "x"), NOW, 1, "x".repeat(5000), "host"));

        assertThat(this.repository.findAll().get("V:4").errorMessage()).hasSize(ChangelogEntry.MAX_ERROR_LENGTH)
                .endsWith("...");
    }

    @Test
    void anotherRepositoryOnTheSameCollectionSeesTheEntries() {
        this.repository.recordInNewTransaction(ChangelogEntry.success(script("V1__a.groovy", "a"), NOW, 5, "host"));

        assertThat(new MongoChangelogRepository(this.database, "GB_CHANGELOG").findAll()).containsOnlyKeys("V:1");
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
