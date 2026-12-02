package cz.groovybase.testapp;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.LazyInitializationExcludeFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

import cz.groovybase.autoconfigure.ExitHandler;
import cz.groovybase.autoconfigure.GroovyBaseScriptSupport;
import cz.groovybase.autoconfigure.GroovyBaseStore;
import cz.groovybase.autoconfigure.GroovyBaseTrigger;
import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.dependency.DependencyCheck;
import cz.groovybase.dependency.DependencyStatus;
import cz.groovybase.dependency.DependencyWaiter;
import cz.groovybase.dependency.RetryPolicy;
import cz.groovybase.engine.ScriptBindingsFactory;
import cz.groovybase.engine.ScriptExecutor;
import cz.groovybase.lock.MigrationLock;
import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationResult;
import cz.groovybase.runner.MigrationStateHolder;
import cz.groovybase.runner.RunnerSettings;
import cz.groovybase.script.ScriptCatalog;

/**
 * A minimal application that uses the starter the way a real one would: nothing but the dependency
 * and a data source, with plain JDBC transactions. JPA and MongoDB are on the test classpath only for
 * {@code JpaTestApplication} and {@code MongoTestApplication} and are switched off here.
 */
@SpringBootApplication(excludeName = { "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
        "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration",
        "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration" })
public class TestApplication {

    public static void main(String[] args) {
        SpringApplication.run(TestApplication.class, args);
    }

    @Bean
    GreetingService greetingService() {
        return new GreetingService();
    }

    /**
     * Makes the state of this instance and its application context visible to the test while
     * {@code SpringApplication.run} is still blocked in the scripts, and after a startup that failed:
     * {@code hooks.exposed("state:<test.instance>")}, {@code hooks.exposed("context:<test.instance>")}.
     */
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

    /**
     * Publishes an event while the application context is still being built and tells the test which
     * beans existed right after it ({@code test.early-event=true}). Declared in the application, so it
     * is created before the beans of the auto-configurations.
     */
    @Bean
    @ConditionalOnProperty(name = "test.early-event", havingValue = "true")
    InitializingBean earlyEventPublisher(Environment environment, ConfigurableApplicationContext context) {
        return () -> {
            context.publishEvent("an event published while the context is being built");
            recordCreated(TestHooks.forId(environment.getProperty("test.id", "none")), context, "");
        };
    }

    /**
     * Tells the test which beans exist when the trigger event arrives, before the trigger of groovybase
     * gets it ({@code test.before-trigger-probe=true}).
     */
    @Bean
    @ConditionalOnProperty(name = "test.before-trigger-probe", havingValue = "true")
    BeforeTheTrigger beforeTheTriggerProbe(Environment environment, ConfigurableApplicationContext context) {
        return new BeforeTheTrigger(TestHooks.forId(environment.getProperty("test.id", "none")), context);
    }

    /**
     * For a start with {@code spring.main.lazy-initialization=true}: leaves the beans of groovybase, and
     * the probes above, as eager as they are declared ({@code test.only-groovybase-eager=true}). Every
     * other bean is then created only when somebody asks for it, so whatever exists before the trigger
     * event is there because groovybase asked for it.
     */
    @Bean
    @ConditionalOnProperty(name = "test.only-groovybase-eager", havingValue = "true")
    static LazyInitializationExcludeFilter groovyBaseBeansKeepTheirOwnLaziness() {
        return (beanName, beanDefinition, beanType) -> beanName.toLowerCase().contains("groovybase")
                || beanName.equals("earlyEventPublisher") || beanName.equals("beforeTheTriggerProbe");
    }

    private static void recordCreated(TestHooks hooks, ConfigurableApplicationContext context, String prefix) {
        ConfigurableListableBeanFactory beans = context.getBeanFactory();
        Map<String, Class<?>> types = Map.of("trigger", GroovyBaseTrigger.class, "runner", GroovyBaseRunner.class,
                "store", GroovyBaseStore.class, "script support", GroovyBaseScriptSupport.class,
                "transaction manager", PlatformTransactionManager.class, "data source", DataSource.class);
        types.forEach((label, type) -> {
            boolean created = false;
            for (String name : beans.getBeanNamesForType(type, true, false)) {
                created |= beans.containsSingleton(name);
            }
            hooks.record(prefix + label + " created=" + created);
        });
    }

    /** Gets the trigger event before the trigger of groovybase, which comes last. */
    static final class BeforeTheTrigger implements ApplicationListener<ApplicationReadyEvent>, Ordered {

        private final TestHooks hooks;

        private final ConfigurableApplicationContext context;

        BeforeTheTrigger(TestHooks hooks, ConfigurableApplicationContext context) {
            this.hooks = hooks;
            this.context = context;
        }

        @Override
        public void onApplicationEvent(ApplicationReadyEvent event) {
            recordCreated(this.hooks, this.context, "before the trigger event: ");
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }

    /**
     * A runner of the application's own that wraps the run, in place of the one of the
     * auto-configuration ({@code test.custom-runner=true}).
     */
    @Bean
    @ConditionalOnProperty(name = "test.custom-runner", havingValue = "true")
    GroovyBaseRunner customRunner(ScriptCatalog catalog, ChangelogRepository changelog, MigrationLock lock,
            DependencyWaiter dependencies, ObjectProvider<ScriptExecutor> executors,
            ScriptBindingsFactory bindingsFactory, GroovyBaseScriptSupport support, RunnerSettings settings,
            MigrationStateHolder stateHolder, Environment environment) {
        TestHooks hooks = TestHooks.forId(environment.getProperty("test.id", "none"));
        return new GroovyBaseRunner(catalog, changelog, lock, dependencies, executors.orderedStream().toList(),
                bindingsFactory, support.transactionTemplate(), settings, stateHolder) {

            @Override
            public MigrationResult run() {
                hooks.record("run of the custom runner");
                return super.run();
            }
        };
    }

    /**
     * A dependency check provided by the application. It becomes available at the third attempt and
     * tells the test about every attempt.
     */
    @Bean
    @ConditionalOnProperty(name = "test.custom-dependency", havingValue = "true")
    DependencyCheck warehouseDependencyCheck(Environment environment) {
        TestHooks hooks = TestHooks.forId(environment.getProperty("test.id", "none"));
        AtomicInteger attempts = new AtomicInteger();
        return new DependencyCheck() {

            @Override
            public String name() {
                return "warehouse";
            }

            @Override
            public RetryPolicy retryPolicy() {
                return new RetryPolicy(Duration.ofMillis(20), 1.0, Duration.ofMillis(20));
            }

            @Override
            public DependencyStatus check() {
                int attempt = attempts.incrementAndGet();
                hooks.record("warehouse check " + attempt);
                return attempt >= 3 ? DependencyStatus.up() : DependencyStatus.down("warming up");
            }
        };
    }

    /** Tests that must not end the JVM get the exit code recorded instead ({@code test.exit=record}, default). */
    @Bean
    @ConditionalOnProperty(name = "test.exit", havingValue = "record", matchIfMissing = true)
    RecordingExitHandler recordingExitHandler() {
        return new RecordingExitHandler();
    }

    /** What the README recommends for tests of an application: fail instead of ending the JVM. */
    @Bean
    @ConditionalOnProperty(name = "test.exit", havingValue = "throw")
    ExitHandler throwingExitHandler() {
        return exitCode -> {
            throw new IllegalStateException("groovybase failed with exit code " + exitCode);
        };
    }
}
