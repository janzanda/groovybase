package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.lock.MigrationLock;

/**
 * Which store {@code groovybase.store} leads to, and what the application is told when the store it
 * asks for is not possible.
 */
class GroovyBaseStoreSelectorTest {

    @TempDir
    Path localDir;

    private final GroovyBaseProperties properties = new GroovyBaseProperties();

    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();

    private final List<GroovyBaseStoreFactory> factories = new ArrayList<>();

    private ClassLoader classLoader = getClass().getClassLoader();

    /** A store factory like the one the MongoDB integration registers. */
    private static final class FakeMongoFactory implements GroovyBaseStoreFactory {

        private final boolean available;

        FakeMongoFactory(boolean available) {
            this.available = available;
        }

        @Override
        public StoreType type() {
            return StoreType.MONGODB;
        }

        @Override
        public boolean isAvailable() {
            return this.available;
        }

        @Override
        public String requirement() {
            return "MongoDatabaseFactory bean";
        }

        @Override
        public GroovyBaseStore create(GroovyBaseProperties properties, String instanceId) {
            ChangelogRepository changelog = new ChangelogRepository() {

                @Override
                public void ensureTable() {
                }

                @Override
                public Map<String, ChangelogEntry> findAll() {
                    return Map.of();
                }

                @Override
                public void record(ChangelogEntry entry) {
                }

                @Override
                public void recordInNewTransaction(ChangelogEntry entry) {
                }
            };
            MigrationLock lock = waitTimeout -> null;
            return new GroovyBaseStore(StoreType.MONGODB, "fake MongoDB of " + instanceId, changelog, lock);
        }
    }

    private static DataSource h2(String name) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:selector-" + name);
        return dataSource;
    }

    /** Hides the classes of the given packages, as if their jar were not on the class path. */
    private void hide(String... packagePrefixes) {
        this.classLoader = new ClassLoader(getClass().getClassLoader()) {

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

    private GroovyBaseStore select() {
        this.properties.setLocalDir(this.localDir.toString());
        return new GroovyBaseStoreSelector(this.properties, "host/1234", this.beans.getBeanProvider(DataSource.class),
                this.factories, this.classLoader).select();
    }

    @Test
    void autoUsesTheDatabaseOfTheApplication() {
        this.beans.registerSingleton("dataSource", h2("single"));
        this.factories.add(new FakeMongoFactory(true));

        GroovyBaseStore store = select();

        assertThat(store.type()).isEqualTo(StoreType.JDBC);
        assertThat(store.changelog().joinsScriptTransaction()).isTrue();
        assertThat(this.localDir).isEmptyDirectory();
    }

    @Test
    void autoDoesNotGuessBetweenSeveralDataSources() {
        this.beans.registerSingleton("first", h2("first"));
        this.beans.registerSingleton("second", h2("second"));
        this.factories.add(new FakeMongoFactory(true));

        assertThatIllegalStateException().isThrownBy(this::select).withMessageContaining("several DataSource beans")
                .withMessageContaining("@Primary").withMessageContaining("groovybase.store");
        assertThat(this.localDir).isEmptyDirectory();
    }

    @Test
    void autoPrefersMongoDbOverALocalFileWhenThereIsNoDataSource() {
        this.factories.add(new FakeMongoFactory(true));

        GroovyBaseStore store = select();

        assertThat(store.type()).isEqualTo(StoreType.MONGODB);
        assertThat(store.description()).isEqualTo("fake MongoDB of host/1234");
        assertThat(this.localDir).isEmptyDirectory();
    }

    @Test
    void autoFallsBackToALocalDatabaseWhenTheApplicationHasNoDatabaseAtAll() {
        this.factories.add(new FakeMongoFactory(false));

        GroovyBaseStore store = select();

        assertThat(store.type()).isEqualTo(StoreType.LOCAL);
        assertThat(store.description()).contains("H2").contains(this.localDir.toString());
        assertThat(store.changelog().joinsScriptTransaction()).isFalse();
    }

    @Test
    void localStoreUsesSqliteWhenH2IsNotThere() {
        hide("org.h2.");

        GroovyBaseStore store = select();
        store.changelog().ensureTable();

        assertThat(store.type()).isEqualTo(StoreType.LOCAL);
        assertThat(store.description()).contains("SQLITE");
        assertThat(this.localDir.resolve("groovybase.sqlite")).isRegularFile();
    }

    @Test
    void autoExplainsWhatIsMissingWhenNothingIsAvailable() {
        hide("org.h2.", "org.sqlite.");
        this.factories.add(new FakeMongoFactory(false));

        assertThatIllegalStateException().isThrownBy(this::select).withMessageContaining("no DataSource bean")
                .withMessageContaining("no MongoDatabaseFactory bean").withMessageContaining("com.h2database:h2")
                .withMessageContaining("org.xerial:sqlite-jdbc").withMessageContaining("groovybase.enabled=false");
    }

    @Test
    void jdbcNeedsADataSource() {
        this.properties.setStore(StoreType.JDBC);

        assertThatIllegalStateException().isThrownBy(this::select)
                .withMessageContaining("groovybase.store=jdbc needs exactly one DataSource bean");
        assertThat(this.localDir).isEmptyDirectory();
    }

    @Test
    void mongodbNeedsTheModuleAndADatabase() {
        this.properties.setStore(StoreType.MONGODB);
        this.beans.registerSingleton("dataSource", h2("with-mongo"));

        assertThatIllegalStateException().isThrownBy(this::select)
                .withMessageContaining("io.github.janzanda:groovybase-mongodb");

        this.factories.add(new FakeMongoFactory(false));
        assertThatIllegalStateException().isThrownBy(this::select)
                .withMessageContaining("groovybase.store=mongodb needs MongoDatabaseFactory bean");

        this.factories.set(0, new FakeMongoFactory(true));
        assertThat(select().type()).isEqualTo(StoreType.MONGODB);
    }

    @Test
    void localCanBeForcedForAnApplicationWithADatabase() {
        this.properties.setStore(StoreType.LOCAL);
        this.beans.registerSingleton("dataSource", h2("forced-local"));
        this.factories.add(new FakeMongoFactory(true));

        GroovyBaseStore store = select();

        assertThat(store.type()).isEqualTo(StoreType.LOCAL);
        assertThat(store.changelog().joinsScriptTransaction()).isFalse();
    }

    @Test
    void localNeedsAnEmbeddedDatabaseDriver() {
        this.properties.setStore(StoreType.LOCAL);
        hide("org.h2.", "org.sqlite.");

        assertThatIllegalStateException().isThrownBy(this::select).withMessageContaining("groovybase.store=local needs")
                .withMessageContaining("com.h2database:h2").withMessageContaining("org.xerial:sqlite-jdbc");
    }
}
