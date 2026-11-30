package cz.groovybase.testapp;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import cz.groovybase.autoconfigure.ExitHandler;
import cz.groovybase.dependency.DependencyCheck;
import cz.groovybase.dependency.DependencyStatus;
import cz.groovybase.dependency.RetryPolicy;
import cz.groovybase.runner.MigrationStateHolder;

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
