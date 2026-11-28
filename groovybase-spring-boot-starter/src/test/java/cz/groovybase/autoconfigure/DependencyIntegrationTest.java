package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ConfigurableApplicationContext;

import com.sun.net.httpserver.HttpServer;

import cz.groovybase.runner.FailureKind;
import cz.groovybase.runner.MigrationPhase;

/**
 * Waiting for external dependencies before the scripts run, against a fake HTTP server and a TCP port.
 */
@Timeout(120)
class DependencyIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    private static final String RECORD_REQUESTS = """
            import cz.groovybase.testapp.TestHooks

            def hooks = TestHooks.forId(env.getProperty('test.id'))
            hooks.record('script ran after ' + hooks.exposed('requests').get() + ' health requests')
            jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
            """;

    private HttpServer server;

    /** Number of health requests answered so far. */
    private final AtomicInteger requests = new AtomicInteger();

    /** The health endpoint answers 503 until this many requests have been made. */
    private final AtomicInteger unavailableFor = new AtomicInteger();

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    @BeforeEach
    void startServer() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.server.createContext("/actuator/health", exchange -> {
            int request = this.requests.incrementAndGet();
            exchange.sendResponseHeaders(request > this.unavailableFor.get() ? 200 : 503, -1);
            exchange.close();
        });
        this.server.start();
        hooks().expose("requests", this.requests);
    }

    @AfterEach
    void stopServer() {
        this.server.stop(0);
    }

    private String[] httpDependency(String... more) {
        String[] base = { "groovybase.dependencies[0].type=http",
                "groovybase.dependencies[0].name=identity-service",
                "groovybase.dependencies[0].url=http://127.0.0.1:" + this.server.getAddress().getPort()
                        + "/actuator/health",
                "groovybase.dependencies[0].retry.initial-interval=30ms",
                "groovybase.dependencies[0].retry.multiplier=1.5",
                "groovybase.dependencies[0].retry.max-interval=200ms" };
        String[] all = new String[base.length + more.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(more, 0, all, base.length, more.length);
        return all;
    }

    @Test
    void scriptsRunOnlyAfterTheHttpDependencyBecomesAvailable() {
        this.unavailableFor.set(3);
        script("V1__one.groovy", RECORD_REQUESTS);

        ConfigurableApplicationContext context = start(httpDependency());

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        // three 503 answers, the fourth request got 200, and only then the script ran
        assertThat(hooks().events()).containsExactly("script ran after 4 health requests");
        assertThat(this.requests).hasValue(4);
        assertThat(events(context)).containsExactly("one");
    }

    @Test
    void availableDependencyDoesNotDelayTheScripts() {
        script("V1__one.groovy", RECORD_REQUESTS);

        ConfigurableApplicationContext context = start(httpDependency());

        assertThat(hooks().events()).containsExactly("script ran after 1 health requests");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
    }

    @Test
    void unexpectedHttpStatusCountsAsUnavailable() {
        script("V1__one.groovy", RECORD_REQUESTS);

        ConfigurableApplicationContext context = start(
                httpDependency("groovybase.dependencies[0].expected-status=204", "groovybase.dependencies-timeout=300ms"));

        assertThat(state(context).failureKind()).isEqualTo(FailureKind.DEPENDENCY_TIMEOUT);
        assertThat(state(context).message()).contains("identity-service").contains("HTTP 200").contains("expected 204");
        assertThat(hooks().events()).isEmpty();
    }

    @Test
    void dependencyTimeoutFailsTheStartByDefault() {
        this.unavailableFor.set(Integer.MAX_VALUE);
        script("V1__one.groovy", RECORD_REQUESTS);

        ConfigurableApplicationContext context = start(httpDependency("groovybase.dependencies-timeout=400ms"));

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state(context).failureKind()).isEqualTo(FailureKind.DEPENDENCY_TIMEOUT);
        assertThat(state(context).message()).contains("identity-service").contains("HTTP 503");
        assertThat(exitCodes(context)).containsExactly(ExitCodes.DEPENDENCY_TIMEOUT);
        assertThat(hooks().events()).isEmpty();
        assertThat(events(context)).isEmpty();
        assertThat(this.requests.get()).isGreaterThan(1);
        assertThat(tableExists(context, "GB_CHANGELOG")).isFalse();
        assertThat(tableExists(context, "GB_LOCK")).isFalse();
    }

    @Test
    void dependencyTimeoutWithSkipLeavesScriptsForTheNextStart() {
        this.unavailableFor.set(Integer.MAX_VALUE);
        script("V1__one.groovy", RECORD_REQUESTS);

        ConfigurableApplicationContext first = start(httpDependency("groovybase.dependencies-timeout=400ms",
                "groovybase.dependencies-on-timeout=skip"));

        assertThat(state(first).phase()).isEqualTo(MigrationPhase.SKIPPED);
        assertThat(state(first).message()).contains("identity-service");
        assertThat(exitCodes(first)).isEmpty();
        assertThat(hooks().events()).isEmpty();
        assertThat(events(first)).isEmpty();
        // the application itself is up and ready
        assertThat(first.isRunning()).isTrue();
        assertThat(first.getBean(ApplicationAvailability.class).getReadinessState())
                .isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
        Health health = first.getBean("groovybaseHealthIndicator", HealthIndicator.class).health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("state", "skipped");
        first.close();

        // next start, the dependency is back: the scripts run
        this.unavailableFor.set(0);
        ConfigurableApplicationContext second = start(httpDependency("groovybase.dependencies-timeout=400ms",
                "groovybase.dependencies-on-timeout=skip"));

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(second)).containsExactly("one");
    }

    @Test
    void scriptsRunOnlyAfterTheTcpPortAcceptsConnections() throws Exception {
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        script("V1__one.groovy", """
                import cz.groovybase.testapp.TestHooks
                TestHooks.forId(env.getProperty('test.id')).record('script ran')
                """);
        Thread opener = new Thread(() -> {
            try {
                Thread.sleep(700);
                try (ServerSocket listening = new ServerSocket(port, 5, InetAddress.getLoopbackAddress())) {
                    hooks().record("port opened");
                    hooks().await("test-finished");
                }
            }
            catch (IOException | InterruptedException ex) {
                hooks().record("opener failed: " + ex);
            }
        });
        opener.start();
        try {
            ConfigurableApplicationContext context = start("groovybase.dependencies[0].type=tcp",
                    "groovybase.dependencies[0].host=127.0.0.1", "groovybase.dependencies[0].port=" + port,
                    "groovybase.dependencies[0].timeout=500ms",
                    "groovybase.dependencies[0].retry.initial-interval=50ms",
                    "groovybase.dependencies[0].retry.max-interval=100ms");

            assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
            assertThat(hooks().events()).containsExactly("port opened", "script ran");
        }
        finally {
            hooks().signal("test-finished");
            opener.join();
        }
    }

    @Test
    void dependencyCheckBeanOfTheApplicationIsWaitedFor() {
        script("V1__one.groovy", """
                import cz.groovybase.testapp.TestHooks
                TestHooks.forId(env.getProperty('test.id')).record('script ran')
                """);

        ConfigurableApplicationContext context = start(httpDependency("test.custom-dependency=true"));

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(hooks().events()).containsExactly("warehouse check 1", "warehouse check 2", "warehouse check 3",
                "script ran");
        assertThat(this.requests).hasValue(1);
    }

    private static boolean tableExists(ConfigurableApplicationContext context, String table) {
        return Boolean.TRUE.equals(jdbc(context).queryForObject(
                "SELECT COUNT(*) > 0 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?", Boolean.class, table));
    }
}
