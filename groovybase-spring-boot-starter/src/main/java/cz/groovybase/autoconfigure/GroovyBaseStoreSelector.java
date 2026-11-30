package cz.groovybase.autoconfigure;

import java.nio.file.Path;
import java.util.List;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import cz.groovybase.changelog.JdbcChangelogRepository;
import cz.groovybase.jdbc.LocalDatabase;
import cz.groovybase.lock.JdbcMigrationLock;

/**
 * Decides where the changelog and the lock are kept ({@code groovybase.store}).
 *
 * <p>With {@code auto} the order is: the database of the application, then the stores of optional
 * integrations (MongoDB), then a local embedded database. The local store is a fallback for
 * applications that have no database at all, so it is never chosen when the application has a
 * {@code DataSource} it could not decide on.
 */
final class GroovyBaseStoreSelector {

    private static final Logger log = LoggerFactory.getLogger(GroovyBaseStoreSelector.class);

    private final GroovyBaseProperties properties;

    private final String instanceId;

    private final ObjectProvider<DataSource> dataSources;

    private final List<GroovyBaseStoreFactory> factories;

    private final ClassLoader classLoader;

    GroovyBaseStoreSelector(GroovyBaseProperties properties, String instanceId, ObjectProvider<DataSource> dataSources,
            List<GroovyBaseStoreFactory> factories, ClassLoader classLoader) {
        this.properties = properties;
        this.instanceId = instanceId;
        this.dataSources = dataSources;
        this.factories = factories;
        this.classLoader = classLoader;
    }

    GroovyBaseStore select() {
        return switch (this.properties.getStore()) {
            case JDBC -> jdbc(requireDataSource());
            case MONGODB -> mongodb();
            case LOCAL -> local(requireLocalEngine(), false);
            case AUTO -> auto();
        };
    }

    private GroovyBaseStore auto() {
        DataSource dataSource = this.dataSources.getIfUnique();
        if (dataSource != null) {
            return jdbc(dataSource);
        }
        if (this.dataSources.stream().findAny().isPresent()) {
            throw new IllegalStateException("groovybase found several DataSource beans and none of them is marked"
                    + " @Primary, so it cannot tell which database its changelog and lock tables belong to. Mark one"
                    + " as @Primary, or choose another store with groovybase.store.");
        }
        for (GroovyBaseStoreFactory factory : this.factories) {
            if (factory.isAvailable()) {
                GroovyBaseStore store = factory.create(this.properties, this.instanceId);
                log.info("The application has no DataSource; groovybase keeps its changelog and lock in {}",
                        store.description());
                return store;
            }
        }
        LocalDatabase.Engine engine = LocalDatabase.detect(this.classLoader);
        if (engine != null) {
            return local(engine, true);
        }
        StringBuilder message = new StringBuilder("groovybase has nowhere to keep its changelog and lock: the"
                + " application has no DataSource bean");
        for (GroovyBaseStoreFactory factory : this.factories) {
            message.append(", no ").append(factory.requirement());
        }
        message.append(", and no embedded database driver for a local store is on the class path. Give the application"
                + " a database (for JDBC: spring-boot-starter-jdbc and spring.datasource.url), or add ")
                .append(LocalDatabase.Engine.H2.artifact()).append(" or ").append(LocalDatabase.Engine.SQLITE.artifact())
                .append(" to keep the changelog in a local file, or switch groovybase off with groovybase.enabled=false.");
        throw new IllegalStateException(message.toString());
    }

    private DataSource requireDataSource() {
        DataSource dataSource = this.dataSources.getIfUnique();
        if (dataSource == null) {
            throw new IllegalStateException("groovybase.store=jdbc needs exactly one DataSource bean (or one marked"
                    + " @Primary) for its changelog and lock tables. Declare one, or choose another store with"
                    + " groovybase.store.");
        }
        return dataSource;
    }

    private GroovyBaseStore jdbc(DataSource dataSource) {
        return new GroovyBaseStore(StoreType.JDBC,
                "the tables " + this.properties.getTable() + " and " + this.properties.getLockTable()
                        + " in the database of the application",
                new JdbcChangelogRepository(dataSource, this.properties.getTable()), new JdbcMigrationLock(dataSource,
                        this.properties.getLockTable(), this.instanceId, this.properties.getLockTtl()));
    }

    private GroovyBaseStore mongodb() {
        GroovyBaseStoreFactory factory = this.factories.stream()
                .filter(candidate -> candidate.type() == StoreType.MONGODB).findFirst()
                .orElseThrow(() -> new IllegalStateException("groovybase.store=mongodb needs the module"
                        + " io.github.janzanda:groovybase-mongodb and Spring Data MongoDB on the class path."));
        if (!factory.isAvailable()) {
            throw new IllegalStateException("groovybase.store=mongodb needs " + factory.requirement() + ".");
        }
        return factory.create(this.properties, this.instanceId);
    }

    private LocalDatabase.Engine requireLocalEngine() {
        LocalDatabase.Engine engine = LocalDatabase.detect(this.classLoader);
        if (engine == null) {
            throw new IllegalStateException("groovybase.store=local needs an embedded database driver on the class"
                    + " path: add " + LocalDatabase.Engine.H2.artifact() + " or " + LocalDatabase.Engine.SQLITE.artifact()
                    + ".");
        }
        return engine;
    }

    private GroovyBaseStore local(LocalDatabase.Engine engine, boolean fallback) {
        Path directory = Path.of(this.properties.getLocalDir().trim());
        DataSource dataSource = LocalDatabase.open(engine, directory);
        Path file = LocalDatabase.file(engine, directory);
        log.info("{}groovybase keeps its changelog and lock in the local {} database {}. The file is not shared with"
                + " other machines, and if it is lost all scripts run again; keep it on storage that survives"
                + " restarts (groovybase.local-dir).", fallback ? "The application has no DataSource; " : "", engine,
                file);
        // The file is not the database the scripts' transactions run on, so records cannot join them.
        return new GroovyBaseStore(StoreType.LOCAL, "the local " + engine + " database " + file,
                new JdbcChangelogRepository(dataSource, this.properties.getTable(), false), new JdbcMigrationLock(
                        dataSource, this.properties.getLockTable(), this.instanceId, this.properties.getLockTtl()));
    }
}
