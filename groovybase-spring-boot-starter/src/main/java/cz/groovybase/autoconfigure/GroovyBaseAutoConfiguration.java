package cz.groovybase.autoconfigure;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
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
import cz.groovybase.script.ScriptCatalog;
import cz.groovybase.script.ScriptLocator;
import cz.groovybase.targets.MigrationTargetProvider;
import cz.groovybase.targets.TargetSettings;

/**
 * Auto-configuration of groovybase: scripts of a master file, executed after the application has started.
 *
 * <p>Active unless {@code groovybase.enabled=false} or {@code groovybase.mode=off}. Every bean can be
 * replaced by defining a bean of the same type.
 *
 * <p>While the application context is built, groovybase reads its configuration and its scripts and
 * nothing else. The beans that need the database of the application (the store, the changelog, the lock,
 * what scripts are given, the runner) are {@link Lazy}: they are created when the trigger asks for the
 * runner, which is when the trigger event arrives. Until then groovybase asks neither for a
 * {@code DataSource} nor for a transaction manager.
 *
 * <p>An application that has a {@link MigrationTargetProvider} bean gets the scripts run once for every
 * target of it. The changelog and the lock are then tables in the database of each target, and the
 * store, the changelog and the lock beans of this configuration are not used.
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

    /**
     * The scripts are the ones the master file lists. An application without a master file at the
     * default location has no scripts; a master file that was configured must exist.
     */
    @Bean
    @ConditionalOnMissingBean
    ScriptLocator groovyBaseScriptLocator(GroovyBaseProperties properties, ApplicationContext context) {
        String masterFile = properties.getMasterFile().trim();
        if (masterFile.equals(GroovyBaseProperties.DEFAULT_MASTER_FILE) && !context.getResource(masterFile).exists()) {
            log.info("There is no master file {}; groovybase has no scripts to run", masterFile);
            return List::of;
        }
        log.info("Scripts are taken from the master file {}, in the order it lists them", masterFile);
        return new MasterFileScriptLocator(context, masterFile);
    }

    /**
     * Loading the catalog validates the scripts, so an invalid set of scripts fails the startup. That
     * includes a script in a language no executor runs: the runner would refuse it as well, but the
     * runner is created only when the trigger event arrives.
     */
    @Bean
    @ConditionalOnMissingBean
    ScriptCatalog groovyBaseScriptCatalog(ScriptLocator locator, ObjectProvider<ScriptExecutor> executors) {
        ScriptCatalog catalog = ScriptCatalog.load(locator);
        GroovyBaseRunner.requireExecutors(catalog, executors.orderedStream().toList());
        return catalog;
    }

    @Bean
    @ConditionalOnMissingBean
    GroovyScriptExecutor groovyBaseGroovyScriptExecutor(ApplicationContext context) {
        return new GroovyScriptExecutor(context.getClassLoader());
    }

    /**
     * What the configuration says, and nothing that would need the database: whether there is a
     * transaction manager to run a script in is found out by the runner, when it runs.
     */
    @Bean
    @ConditionalOnMissingBean
    RunnerSettings groovyBaseRunnerSettings(GroovyBaseProperties properties) {
        return new RunnerSettings(properties.getLockTimeout(), properties.getChecksumMismatch(),
                properties.isTransactional(), properties.getDependenciesOnTimeout(), RunnerSettings.newInstanceId(),
                properties.getOrphanedEntries());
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
    @Lazy
    @ConditionalOnMissingBean
    ChangelogRepository groovyBaseChangelogRepository(ObjectProvider<GroovyBaseStore> store) {
        return store.getObject().changelog();
    }

    @Bean
    @Lazy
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
    @Lazy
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
    @Lazy
    @ConditionalOnMissingBean
    ScriptBindingsFactory groovyBaseScriptBindingsFactory(ApplicationContext context,
            GroovyBaseScriptSupport support) {
        return new DefaultScriptBindingsFactory(context, support.jdbcTemplate(), support.transactionTemplate());
    }

    /**
     * The changelog and the lock are asked for only where they are used: an application with a
     * {@link MigrationTargetProvider} has them in the database of every target instead.
     */
    @Bean
    @Lazy
    @ConditionalOnMissingBean
    GroovyBaseRunner groovyBaseRunner(ScriptCatalog catalog, ObjectProvider<ChangelogRepository> changelog,
            ObjectProvider<MigrationLock> lock, ObjectProvider<MigrationTargetProvider> targetProviders,
            ObjectProvider<DataSource> dataSource, DependencyWaiter dependencies,
            ObjectProvider<ScriptExecutor> executors, ScriptBindingsFactory bindingsFactory,
            GroovyBaseScriptSupport support, RunnerSettings settings, MigrationStateHolder stateHolder,
            GroovyBaseProperties properties, ApplicationContext context) {
        TransactionOperations scriptTransactions = support.transactionTemplate() != null
                ? support.transactionTemplate() : TransactionOperations.withoutTransaction();
        MigrationTargetProvider targets = targetProviders.getIfUnique();
        if (targets == null && targetProviders.stream().findAny().isPresent()) {
            throw new IllegalStateException("groovybase found several MigrationTargetProvider beans and none of them"
                    + " is marked @Primary, so it cannot tell which one lists the targets. Declare one such bean.");
        }
        if (targets == null) {
            return new GroovyBaseRunner(catalog, changelog.getObject(), lock.getObject(), dependencies,
                    executors.orderedStream().toList(), bindingsFactory, scriptTransactions, settings, stateHolder);
        }
        requireStoreOfTargets(properties, context);
        DataSource scriptDataSource = dataSource.getIfUnique();
        log.info("The scripts are run on every target of the MigrationTargetProvider; a target keeps its changelog"
                + " and its lock in the tables {} and {} of its own database", properties.getTable(),
                properties.getLockTable());
        if (scriptDataSource == null) {
            log.info("The application has no single DataSource bean, so the record of a script is written through"
                    + " the DataSource of its target once the transaction of the script has committed");
        }
        return new GroovyBaseRunner(catalog, targets,
                new TargetSettings(properties.getTable(), properties.getLockTable(), properties.getLockTtl(),
                        properties.getTargets().getOnFailure()),
                scriptDataSource, dependencies, executors.orderedStream().toList(), bindingsFactory, scriptTransactions,
                settings, stateHolder);
    }

    /**
     * With targets the changelog and the lock are tables in the database of each target. Anything else the
     * application asked for would be left unused without a word, so it is refused instead.
     */
    private static void requireStoreOfTargets(GroovyBaseProperties properties, ApplicationContext context) {
        if (properties.getStore() != StoreType.AUTO && properties.getStore() != StoreType.JDBC) {
            throw new IllegalStateException("The application has a MigrationTargetProvider bean and groovybase.store="
                    + properties.getStore().name().toLowerCase() + ". With targets, the changelog and the lock are"
                    + " tables in the database of each target: set groovybase.store to jdbc, or leave it out.");
        }
        refuseBeanOfTheApplication(context, GroovyBaseStore.class, "groovyBaseStore");
        refuseBeanOfTheApplication(context, ChangelogRepository.class, "groovyBaseChangelogRepository");
        refuseBeanOfTheApplication(context, MigrationLock.class, "groovyBaseMigrationLock");
    }

    /** Looks at the bean definitions only: none of the beans is created. */
    private static void refuseBeanOfTheApplication(ApplicationContext context, Class<?> type, String ownBeanName) {
        List<String> names = Arrays.stream(context.getBeanNamesForType(type, true, false))
                .filter(name -> !declaredHere(context, name, ownBeanName)).toList();
        if (!names.isEmpty()) {
            throw new IllegalStateException("The application has a MigrationTargetProvider bean and a "
                    + type.getSimpleName() + " bean of its own (" + String.join(", ", names) + "). With targets,"
                    + " groovybase creates the changelog and the lock of every target itself, in the database of the"
                    + " target, and the bean would not be used. Remove the bean, or the MigrationTargetProvider.");
        }
    }

    /**
     * Whether the bean is the one this configuration declares. An application may give a bean of its own
     * the very name, so the name decides only where the definition does not say which class declared it.
     */
    private static boolean declaredHere(ApplicationContext context, String beanName, String ownBeanName) {
        if (context instanceof ConfigurableApplicationContext configurable) {
            ConfigurableListableBeanFactory beanFactory = configurable.getBeanFactory();
            if (beanFactory.containsBeanDefinition(beanName)
                    && beanFactory.getBeanDefinition(beanName) instanceof AnnotatedBeanDefinition definition
                    && definition.getFactoryMethodMetadata() != null) {
                return GroovyBaseAutoConfiguration.class.getName()
                        .equals(definition.getFactoryMethodMetadata().getDeclaringClassName());
            }
        }
        return beanName.equals(ownBeanName);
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
