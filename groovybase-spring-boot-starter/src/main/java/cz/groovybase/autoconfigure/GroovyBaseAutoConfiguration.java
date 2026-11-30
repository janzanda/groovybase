package cz.groovybase.autoconfigure;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.support.ResourcePatternUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.dependency.DependencyCheck;
import cz.groovybase.dependency.DependencyWaiter;
import cz.groovybase.dependency.HttpDependencyCheck;
import cz.groovybase.dependency.RetryPolicy;
import cz.groovybase.dependency.TcpDependencyCheck;
import cz.groovybase.engine.DefaultScriptBindingsFactory;
import cz.groovybase.engine.GroovyScriptExecutor;
import cz.groovybase.engine.ScriptBindingsFactory;
import cz.groovybase.engine.ScriptExecutor;
import cz.groovybase.lock.MigrationLock;
import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationStateHolder;
import cz.groovybase.runner.RunnerSettings;
import cz.groovybase.script.MasterFileScriptLocator;
import cz.groovybase.script.ResourceScriptLocator;
import cz.groovybase.script.ScriptCatalog;
import cz.groovybase.script.ScriptLocator;

/**
 * Auto-configuration of groovybase: versioned scripts executed after the application has started.
 *
 * <p>Active unless {@code groovybase.enabled=false} or {@code groovybase.mode=off}. Every bean can be
 * replaced by defining a bean of the same type.
 */
@AutoConfiguration(afterName = { "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
        "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration" })
@ConditionalOnClass({ JdbcTemplate.class, GroovyBaseRunner.class })
@Conditional(GroovyBaseEnabledCondition.class)
@EnableConfigurationProperties(GroovyBaseProperties.class)
public class GroovyBaseAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(GroovyBaseAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    ScriptLocator groovyBaseScriptLocator(GroovyBaseProperties properties, ApplicationContext context) {
        if (StringUtils.hasText(properties.getMasterFile())) {
            if (StringUtils.hasText(properties.getExternalDir())) {
                throw new IllegalStateException("groovybase.master-file and groovybase.external-dir cannot be"
                        + " combined: the master file is the only source of scripts. To run scripts from a"
                        + " directory, include them in the master file with a file: path.");
            }
            String masterFile = properties.getMasterFile().trim();
            log.info("Scripts are taken from the master file {}, in the order it lists them; groovybase.locations"
                    + " is not used", masterFile);
            return new MasterFileScriptLocator(context, masterFile);
        }
        List<String> locations = new ArrayList<>(properties.getLocations());
        if (StringUtils.hasText(properties.getExternalDir())) {
            Path directory = Path.of(properties.getExternalDir().trim()).toAbsolutePath().normalize();
            if (!Files.isDirectory(directory)) {
                throw new IllegalStateException("groovybase.external-dir '" + directory + "' is not a directory");
            }
            log.warn("groovybase.external-dir is set: scripts from {} are executed with full access to the"
                    + " application. Anyone who can write to that directory can run arbitrary code here.",
                    directory);
            String base = directory.toUri().toString();
            locations.add((base.endsWith("/") ? base : base + "/") + "*." + GroovyScriptExecutor.EXTENSION);
        }
        return new ResourceScriptLocator(ResourcePatternUtils.getResourcePatternResolver(context), locations);
    }

    /** Loading the catalog validates the scripts, so an invalid set of scripts fails the startup. */
    @Bean
    @ConditionalOnMissingBean
    ScriptCatalog groovyBaseScriptCatalog(ScriptLocator locator) {
        return ScriptCatalog.load(locator);
    }

    @Bean
    @ConditionalOnMissingBean
    GroovyScriptExecutor groovyBaseGroovyScriptExecutor(ApplicationContext context) {
        return new GroovyScriptExecutor(context.getClassLoader());
    }

    /** Without a transaction manager there is nothing to run a script in, whatever the configuration says. */
    @Bean
    @ConditionalOnMissingBean
    RunnerSettings groovyBaseRunnerSettings(GroovyBaseProperties properties, GroovyBaseScriptSupport support) {
        return new RunnerSettings(properties.getLockTimeout(), properties.getChecksumMismatch(),
                properties.isTransactional() && support.transactionTemplate() != null,
                properties.getDependenciesOnTimeout(), RunnerSettings.newInstanceId());
    }

    /**
     * Where the changelog and the lock are kept. Created only when one of the two beans below is
     * needed, so an application that brings its own {@link ChangelogRepository} and
     * {@link MigrationLock} needs none of the stores.
     */
    @Bean
    @Lazy
    @ConditionalOnMissingBean
    GroovyBaseStore groovyBaseStore(GroovyBaseProperties properties, RunnerSettings settings,
            ObjectProvider<DataSource> dataSource, ObjectProvider<GroovyBaseStoreFactory> factories,
            ApplicationContext context) {
        return new GroovyBaseStoreSelector(properties, settings.instanceId(), dataSource,
                factories.orderedStream().toList(), context.getClassLoader()).select();
    }

    @Bean
    @ConditionalOnMissingBean
    ChangelogRepository groovyBaseChangelogRepository(ObjectProvider<GroovyBaseStore> store) {
        return store.getObject().changelog();
    }

    @Bean
    @ConditionalOnMissingBean
    MigrationLock groovyBaseMigrationLock(ObjectProvider<GroovyBaseStore> store) {
        return store.getObject().lock();
    }

    @Bean
    @ConditionalOnMissingBean
    DependencyWaiter groovyBaseDependencyWaiter(GroovyBaseProperties properties,
            ObjectProvider<DependencyCheck> customChecks) {
        List<DependencyCheck> checks = new ArrayList<>();
        for (GroovyBaseProperties.Dependency dependency : properties.getDependencies()) {
            checks.add(toCheck(dependency));
        }
        customChecks.orderedStream().forEach(checks::add);
        return new DependencyWaiter(checks, properties.getDependenciesTimeout());
    }

    @Bean
    @ConditionalOnMissingBean
    MigrationStateHolder groovyBaseStateHolder() {
        return new MigrationStateHolder();
    }

    @Bean
    @ConditionalOnMissingBean
    GroovyBaseScriptSupport groovyBaseScriptSupport(ObjectProvider<DataSource> dataSource,
            ObjectProvider<JdbcTemplate> jdbcTemplate, ObjectProvider<PlatformTransactionManager> transactionManager) {
        DataSource source = dataSource.getIfUnique();
        JdbcTemplate jdbc = source != null ? jdbcTemplate.getIfUnique(() -> new JdbcTemplate(source))
                : jdbcTemplate.getIfUnique();
        PlatformTransactionManager manager = transactionManager.getIfUnique();
        if (manager == null && source != null) {
            log.info("No single PlatformTransactionManager bean found; groovybase scripts use plain JDBC"
                    + " transactions on the data source");
            manager = new DataSourceTransactionManager(source);
        }
        if (manager == null) {
            log.info("The application has no DataSource and no single PlatformTransactionManager bean; groovybase"
                    + " scripts run without a transaction");
        }
        return new GroovyBaseScriptSupport(jdbc, manager != null ? new TransactionTemplate(manager) : null);
    }

    @Bean
    @ConditionalOnMissingBean
    ScriptBindingsFactory groovyBaseScriptBindingsFactory(ApplicationContext context,
            GroovyBaseScriptSupport support) {
        return new DefaultScriptBindingsFactory(context, support.jdbcTemplate(), support.transactionTemplate());
    }

    @Bean
    @ConditionalOnMissingBean
    GroovyBaseRunner groovyBaseRunner(ScriptCatalog catalog, ChangelogRepository changelog, MigrationLock lock,
            DependencyWaiter dependencies, ObjectProvider<ScriptExecutor> executors,
            ScriptBindingsFactory bindingsFactory, GroovyBaseScriptSupport support, RunnerSettings settings,
            MigrationStateHolder stateHolder) {
        TransactionOperations scriptTransactions = support.transactionTemplate() != null
                ? support.transactionTemplate() : TransactionOperations.withoutTransaction();
        return new GroovyBaseRunner(catalog, changelog, lock, dependencies, executors.orderedStream().toList(),
                bindingsFactory, scriptTransactions, settings, stateHolder);
    }

    @Bean
    @ConditionalOnMissingBean
    ExitHandler groovyBaseExitHandler(ApplicationContext context) {
        return exitCode -> System.exit(SpringApplication.exit(context, () -> exitCode));
    }

    @Bean
    @ConditionalOnMissingBean
    ReadinessGate groovyBaseReadinessGate(ApplicationContext context,
            ObjectProvider<ApplicationAvailability> availability, GroovyBaseProperties properties) {
        boolean closed = properties.getMode() == GroovyBaseMode.AUTO && properties.isBlockReadiness();
        return new ReadinessGate(context, availability.getIfAvailable(), closed);
    }

    @Bean
    @ConditionalOnMissingBean
    GroovyBaseTrigger groovyBaseTrigger(ObjectProvider<GroovyBaseRunner> runner, GroovyBaseProperties properties,
            ReadinessGate readinessGate, ExitHandler exitHandler, ApplicationContext context) {
        Class<?> triggerEventType;
        try {
            triggerEventType = ClassUtils.forName(properties.getTriggerEvent().trim(), context.getClassLoader());
        }
        catch (ClassNotFoundException | LinkageError ex) {
            throw new IllegalStateException("groovybase.trigger-event: class '" + properties.getTriggerEvent()
                    + "' cannot be loaded", ex);
        }
        return new GroovyBaseTrigger(runner, properties, triggerEventType, readinessGate, exitHandler, context);
    }

    private static DependencyCheck toCheck(GroovyBaseProperties.Dependency dependency) {
        GroovyBaseProperties.Retry retry = dependency.getRetry();
        RetryPolicy policy = new RetryPolicy(retry.getInitialInterval(), retry.getMultiplier(),
                retry.getMaxInterval());
        if (dependency.getType() == GroovyBaseProperties.DependencyType.HTTP) {
            String name = StringUtils.hasText(dependency.getName()) ? dependency.getName() : dependency.getUrl();
            return new HttpDependencyCheck(name, URI.create(dependency.getUrl().trim()),
                    dependency.getExpectedStatus(), dependency.getTimeout(), policy);
        }
        String name = StringUtils.hasText(dependency.getName()) ? dependency.getName()
                : dependency.getHost() + ":" + dependency.getPort();
        return new TcpDependencyCheck(name, dependency.getHost().trim(), dependency.getPort(),
                dependency.getTimeout(), policy);
    }

    /**
     * The MongoDB store, only when the module groovybase-mongodb and Spring Data MongoDB are on the
     * class path. It is used when the application has no DataSource, or with groovybase.store=mongodb.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = { "cz.groovybase.mongodb.MongoChangelogRepository",
            "org.springframework.data.mongodb.MongoDatabaseFactory" })
    static class MongoStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "groovyBaseMongoStoreFactory")
        GroovyBaseStoreFactory groovyBaseMongoStoreFactory(
                ObjectProvider<org.springframework.data.mongodb.MongoDatabaseFactory> databaseFactory) {
            return new MongoStoreFactory(databaseFactory);
        }
    }

    /**
     * Health indicator, only when the health support of Spring Boot (Actuator) is on the classpath.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HealthIndicator.class)
    @ConditionalOnEnabledHealthIndicator("groovybase")
    static class HealthConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "groovybaseHealthIndicator")
        GroovyBaseHealthIndicator groovybaseHealthIndicator(MigrationStateHolder stateHolder,
                GroovyBaseProperties properties) {
            return new GroovyBaseHealthIndicator(stateHolder,
                    properties.getMode() == GroovyBaseMode.AUTO && properties.isBlockReadiness());
        }
    }
}
