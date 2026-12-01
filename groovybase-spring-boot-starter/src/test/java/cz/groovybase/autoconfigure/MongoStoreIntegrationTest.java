package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.bson.Document;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MongoDBContainer;

import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Sorts;

import cz.groovybase.mongoapp.MongoTestApplication;
import cz.groovybase.runner.MigrationPhase;

/**
 * An application that keeps its data in MongoDB and has the module groovybase-mongodb: the changelog
 * and the lock are two collections next to its own.
 */
@Timeout(180)
class MongoStoreIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    private static final String NO_DATA_SOURCE = "spring.autoconfigure.exclude="
            + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration";

    private static final String INSERT_EVENT = "ctx.getBean(org.springframework.data.mongodb.core.MongoTemplate)"
            + ".getCollection('events').insertOne(new org.bson.Document('message', '%s' + ' jdbc='"
            + " + binding.hasVariable('jdbc')))\n";

    private static final AtomicInteger COUNTER = new AtomicInteger();

    private static MongoDBContainer mongo;

    private String mongoUri;

    private static synchronized MongoDBContainer mongo() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        if (mongo == null) {
            mongo = new MongoDBContainer("mongo:8.0");
            mongo.start();
        }
        return mongo;
    }

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    @Override
    protected Class<?> applicationClass() {
        return MongoTestApplication.class;
    }

    @BeforeEach
    void newMongoDatabase() {
        this.mongoUri = "spring.data.mongodb.uri=" + mongo().getConnectionString() + "/app" + COUNTER.incrementAndGet();
    }

    private void mongoScript(String fileName, String event) {
        script(fileName, INSERT_EVENT.formatted(event));
    }

    private static MongoDatabase database(ConfigurableApplicationContext context) {
        return context.getBean(MongoTemplate.class).getDb();
    }

    private static List<String> values(ConfigurableApplicationContext context, String collection, String field) {
        List<String> values = new ArrayList<>();
        for (Document document : database(context).getCollection(collection).find().sort(Sorts.ascending("_id"))) {
            values.add(String.valueOf(document.get(field)));
        }
        return values;
    }

    @Test
    void changelogAndLockAreCollectionsWhenTheApplicationHasNoDataSource() {
        mongoScript("one.groovy", "one");
        mongoScript("two.groovy", "two");

        ConfigurableApplicationContext first = start(NO_DATA_SOURCE, this.mongoUri);

        assertThat(first.getBeanNamesForType(DataSource.class)).isEmpty();
        assertThat(first.getBean(GroovyBaseStore.class).type()).isEqualTo(StoreType.MONGODB);
        assertThat(state(first).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(first)).isEmpty();
        assertThat(values(first, "events", "message")).containsExactly("one jdbc=false", "two jdbc=false");
        assertThat(values(first, "GB_CHANGELOG", "_id")).containsExactly("P:one.groovy", "P:two.groovy");
        assertThat(values(first, "GB_CHANGELOG", "status")).containsExactly("SUCCESS", "SUCCESS");
        assertThat(values(first, "GB_LOCK", "lockedBy")).containsExactly("null");
        first.close();

        // The next start has nothing to do; a new script is the only one that runs.
        mongoScript("three.groovy", "three");
        ConfigurableApplicationContext second = start(NO_DATA_SOURCE, this.mongoUri);

        assertThat(state(second).executed()).isEqualTo(1);
        assertThat(values(second, "events", "message")).containsExactly("one jdbc=false", "two jdbc=false",
                "three jdbc=false");
        assertThat(values(second, "GB_CHANGELOG", "_id")).containsExactly("P:one.groovy", "P:three.groovy",
                "P:two.groovy");
    }

    @Test
    void failedScriptIsRecordedInMongoDbAndRetried() {
        script("one.groovy", "throw new IllegalStateException('not yet')\n");

        ConfigurableApplicationContext first = start(NO_DATA_SOURCE, this.mongoUri);

        assertThat(exitCodes(first)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(values(first, "GB_CHANGELOG", "status")).containsExactly("FAILED");
        assertThat(values(first, "GB_CHANGELOG", "errorMessage")).containsExactly("java.lang.IllegalStateException: not yet");
        first.close();

        mongoScript("one.groovy", "fixed");
        ConfigurableApplicationContext second = start(NO_DATA_SOURCE, this.mongoUri);

        assertThat(exitCodes(second)).isEmpty();
        assertThat(values(second, "events", "message")).containsExactly("fixed jdbc=false");
        assertThat(values(second, "GB_CHANGELOG", "status")).containsExactly("SUCCESS");
        assertThat(values(second, "GB_CHANGELOG", "execCount")).containsExactly("2");
    }

    @Test
    void collectionNamesFollowTheTableProperties() {
        mongoScript("one.groovy", "one");

        ConfigurableApplicationContext context = start(NO_DATA_SOURCE, this.mongoUri, "groovybase.table=my_changelog",
                "groovybase.lock-table=my_lock");

        assertThat(values(context, "my_changelog", "_id")).containsExactly("P:one.groovy");
        assertThat(values(context, "my_lock", "lockedBy")).containsExactly("null");
        assertThat(values(context, "GB_CHANGELOG", "_id")).isEmpty();
    }

    @Test
    void applicationWithBothDatabasesKeepsTheChangelogInItsRelationalDatabaseUnlessToldOtherwise() {
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext jdbcStore = start(this.mongoUri);

        assertThat(jdbcStore.getBean(GroovyBaseStore.class).type()).isEqualTo(StoreType.JDBC);
        assertThat(changelogIds(jdbcStore)).containsExactly("P:one.groovy");
        assertThat(values(jdbcStore, "GB_CHANGELOG", "_id")).isEmpty();
        jdbcStore.close();

        // With the store switched, the changelog in MongoDB is empty, so the script runs again there.
        ConfigurableApplicationContext mongoStore = start(this.mongoUri, "groovybase.store=mongodb");

        assertThat(mongoStore.getBean(GroovyBaseStore.class).type()).isEqualTo(StoreType.MONGODB);
        assertThat(values(mongoStore, "GB_CHANGELOG", "_id")).containsExactly("P:one.groovy");
        assertThat(events(mongoStore)).containsExactly("one", "one");
    }
}
