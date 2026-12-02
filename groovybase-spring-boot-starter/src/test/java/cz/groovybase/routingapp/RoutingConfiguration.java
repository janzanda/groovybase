package cz.groovybase.routingapp;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionOperations;

import cz.groovybase.autoconfigure.GroovyBaseScriptSupport;
import cz.groovybase.autoconfigure.GroovyBaseStore;
import cz.groovybase.autoconfigure.StoreType;
import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.dependency.DependencyWaiter;
import cz.groovybase.engine.ScriptBindingsFactory;
import cz.groovybase.engine.ScriptExecutor;
import cz.groovybase.lock.LockHandle;
import cz.groovybase.lock.MigrationLock;
import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationResult;
import cz.groovybase.runner.MigrationStateHolder;
import cz.groovybase.runner.RunnerSettings;
import cz.groovybase.script.ScriptCatalog;
import cz.groovybase.targets.MigrationTarget;
import cz.groovybase.targets.MigrationTargetProvider;
import cz.groovybase.targets.TargetSettings;
import cz.groovybase.testapp.RecordingExitHandler;
import cz.groovybase.testapp.TestHooks;

/**
 * The beans of {@link RoutingTestApplication}: the databases, the one routing {@code DataSource} that
 * leads to the database chosen for the calling thread, and the bean that lists the databases as targets.
 */
@Configuration(proxyBeanMethods = false)
public class RoutingConfiguration {

    @Bean
    Databases databases(Environment environment) {
        Map<String, DataSource> dataSources = new LinkedHashMap<>();
        for (String name : environment.getRequiredProperty("test.databases").split(",")) {
            String prefix = "test.database." + name + ".";
            dataSources.put(name, new DriverManagerDataSource(environment.getRequiredProperty(prefix + "url"),
                    environment.getRequiredProperty(prefix + "username"),
                    environment.getProperty(prefix + "password", "")));
        }
        return new Databases(dataSources);
    }

    @Bean
    DataSource dataSource(Databases databases, Environment environment) {
        AbstractRoutingDataSource routing = new AbstractRoutingDataSource() {

            @Override
            protected Object determineCurrentLookupKey() {
                return databases.current();
            }
        };
        routing.setTargetDataSources(new HashMap<>(databases.all()));
        routing.setLenientFallback(false);
        // Where a thread without a database chosen is led, if anywhere (test.default-database).
        String byDefault = environment.getProperty("test.default-database");
        if (byDefault != null) {
            routing.setDefaultTargetDataSource(databases.get(byDefault));
        }
        return routing;
    }

    /** The one bean an application with several databases registers ({@code test.targets=false} leaves it out). */
    @Bean
    @ConditionalOnProperty(name = "test.targets", havingValue = "true", matchIfMissing = true)
    MigrationTargetProvider migrationTargets(Databases databases) {
        return () -> databases.names().stream()
                .map(name -> MigrationTarget.of(name, databases.get(name), work -> databases.runWith(name, work)))
                .toList();
    }

    /** A lock of the application's own, which has no place next to targets ({@code test.own-lock=true}). */
    @Bean
    @ConditionalOnProperty(name = "test.own-lock", havingValue = "true")
    MigrationLock ownLock() {
        return lockOfTheApplication();
    }

    /** The same lock under the name groovybase gives the lock it creates ({@code test.own-lock=same-name}). */
    @Bean(name = "groovyBaseMigrationLock")
    @ConditionalOnProperty(name = "test.own-lock", havingValue = "same-name")
    MigrationLock ownLockNamedAsTheOneOfGroovybase() {
        return lockOfTheApplication();
    }

    /** A changelog of the application's own ({@code test.own-changelog=true}). */
    @Bean
    @ConditionalOnProperty(name = "test.own-changelog", havingValue = "true")
    ChangelogRepository ownChangelog() {
        return changelogOfTheApplication();
    }

    /** A store of the application's own ({@code test.own-store=true}). */
    @Bean
    @ConditionalOnProperty(name = "test.own-store", havingValue = "true")
    GroovyBaseStore ownStore() {
        return new GroovyBaseStore(StoreType.JDBC, "the store of the application", changelogOfTheApplication(),
                lockOfTheApplication());
    }

    /**
     * A runner of the application's own that was created the way a runner without targets is
     * ({@code test.own-runner=true}).
     */
    @Bean
    @ConditionalOnProperty(name = "test.own-runner", havingValue = "true")
    GroovyBaseRunner ownRunner(ScriptCatalog catalog, DependencyWaiter dependencies,
            ObjectProvider<ScriptExecutor> executors, ScriptBindingsFactory bindingsFactory, RunnerSettings settings,
            MigrationStateHolder stateHolder) {
        return new GroovyBaseRunner(catalog, changelogOfTheApplication(), lockOfTheApplication(), dependencies,
                executors.orderedStream().toList(), bindingsFactory, TransactionOperations.withoutTransaction(),
                settings, stateHolder);
    }

    /**
     * A runner of the application's own that was given the targets ({@code test.own-runner=with-targets}).
     * It tells the test that it is the one that runs.
     */
    @Bean
    @ConditionalOnProperty(name = "test.own-runner", havingValue = "with-targets")
    GroovyBaseRunner ownRunnerOverTheTargets(ScriptCatalog catalog, MigrationTargetProvider targets,
            DataSource dataSource, DependencyWaiter dependencies, ObjectProvider<ScriptExecutor> executors,
            ScriptBindingsFactory bindingsFactory, GroovyBaseScriptSupport support, RunnerSettings settings,
            MigrationStateHolder stateHolder, Environment environment) {
        List<ScriptExecutor> all = executors.orderedStream().toList();
        return new GroovyBaseRunner(catalog, targets, TargetSettings.defaults(), dataSource, dependencies, all,
                bindingsFactory, support.transactionTemplate(), settings, stateHolder) {

            @Override
            public MigrationResult run() {
                TestHooks.forId(environment.getProperty("test.id", "none")).record("the runner of the application");
                return super.run();
            }
        };
    }

    private static MigrationLock lockOfTheApplication() {
        return new MigrationLock() {

            @Override
            public LockHandle acquire(Duration waitTimeout) {
                throw new IllegalStateException("the lock of the application was asked for");
            }
        };
    }

    private static ChangelogRepository changelogOfTheApplication() {
        return new ChangelogRepository() {

            @Override
            public void ensureTable() {
                throw new IllegalStateException("the changelog of the application was asked for");
            }

            @Override
            public Map<String, ChangelogEntry> findAll() {
                throw new IllegalStateException("the changelog of the application was asked for");
            }

            @Override
            public void record(ChangelogEntry entry) {
                throw new IllegalStateException("the changelog of the application was asked for");
            }

            @Override
            public void recordInNewTransaction(ChangelogEntry entry) {
                throw new IllegalStateException("the changelog of the application was asked for");
            }
        };
    }

    @Bean
    RecordingExitHandler recordingExitHandler() {
        return new RecordingExitHandler();
    }

    /** As in {@code TestApplication}: the state and the context of this instance, for the test to look at. */
    @Bean
    InitializingBean stateExposer(Environment environment, ConfigurableApplicationContext context,
            ObjectProvider<MigrationStateHolder> stateHolder) {
        return () -> {
            TestHooks hooks = TestHooks.forId(environment.getProperty("test.id", "none"));
            String instance = environment.getProperty("test.instance", "default");
            hooks.expose("context:" + instance, context);
            stateHolder.ifAvailable(holder -> hooks.expose("state:" + instance, holder));
        };
    }
}
