package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.runner.MigrationState;
import cz.groovybase.testapp.DataLoadedEvent;
import cz.groovybase.testapp.PlainTriggerEvent;

/**
 * Readiness state and health of the application while scripts run, after they finish and after they
 * fail.
 */
@Timeout(120)
class ReadinessIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    private static final String RECORD_READINESS = """
            import cz.groovybase.testapp.TestHooks
            import org.springframework.boot.availability.ApplicationAvailability

            def availability = ctx.getBean(ApplicationAvailability)
            TestHooks.forId(env.getProperty('test.id'))
                    .record("in script: readiness=${availability.readinessState} liveness=${availability.livenessState}")
            jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
            """;

    private static final String WAIT_FOR_TEST = """
            import cz.groovybase.testapp.TestHooks

            def hooks = TestHooks.forId(env.getProperty('test.id'))
            hooks.signal('script-running')
            hooks.await('proceed')
            if (env.getProperty('test.fail') == 'true') {
                throw new IllegalStateException('import failed')
            }
            jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
            """;

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    private static ReadinessState readiness(ConfigurableApplicationContext context) {
        return context.getBean(ApplicationAvailability.class).getReadinessState();
    }

    private static Health health(ConfigurableApplicationContext context) {
        return context.getBean("groovybaseHealthIndicator", HealthIndicator.class).health();
    }

    private static void awaitFinished(ConfigurableApplicationContext context) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!state(context).phase().isFinished()) {
            assertThat(System.nanoTime()).as("run did not finish within 60 s").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    @Test
    void applicationRefusesTrafficWhileScriptsRunAndAcceptsItAfterwards() {
        script("V1__one.groovy", RECORD_READINESS);

        ConfigurableApplicationContext context = start();

        assertThat(hooks().events()).containsExactly("in script: readiness=REFUSING_TRAFFIC liveness=CORRECT");
        assertThat(readiness(context)).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(health(context).getStatus()).isEqualTo(Status.UP);
        assertThat(health(context).getDetails()).containsEntry("state", "ok").containsEntry("phase", "SUCCEEDED")
                .containsEntry("executedScripts", 1).containsEntry("plannedScripts", 1).containsKey("startedAt")
                .containsKey("finishedAt");
    }

    @Test
    void withoutBlockingTheApplicationIsReadyWhileScriptsRunInTheBackground() throws Exception {
        script("V1__one.groovy", WAIT_FOR_TEST);

        ConfigurableApplicationContext context = start("groovybase.block-readiness=false");

        // SpringApplication.run has returned although the script has not finished
        hooks().await("script-running");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.RUNNING);
        assertThat(state(context).currentScript()).isEqualTo("V1__one.groovy");
        assertThat(readiness(context)).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(health(context).getStatus()).isEqualTo(Status.UP);
        assertThat(health(context).getDetails()).containsEntry("state", "running")
                .containsEntry("currentScript", "V1__one.groovy");
        assertThat(events(context)).isEmpty();

        hooks().signal("proceed");
        awaitFinished(context);

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one");
        assertThat(readiness(context)).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(health(context).getDetails()).containsEntry("state", "ok");
    }

    @Test
    void failureWithStayUnreadyKeepsTheApplicationRunningButNotReady() {
        script("V1__one.groovy", "throw new IllegalStateException('import failed')");

        ConfigurableApplicationContext context = start("groovybase.fail-action=stay-unready");

        assertThat(context.isRunning()).isTrue();
        assertThat(exitCodes(context)).isEmpty();
        assertThat(readiness(context)).isEqualTo(ReadinessState.REFUSING_TRAFFIC);
        assertThat(context.getBean(ApplicationAvailability.class).getLivenessState()).isEqualTo(LivenessState.CORRECT);
        Health health = health(context);
        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("state", "failed").containsEntry("failure", "SCRIPT")
                .containsEntry("failedScript", "V1__one.groovy");
        assertThat(String.valueOf(health.getDetails().get("message"))).contains("import failed");
    }

    @Test
    void failureInTheBackgroundWithStayUnreadyTakesReadinessAway() throws Exception {
        script("V1__one.groovy", WAIT_FOR_TEST);

        ConfigurableApplicationContext context = start("groovybase.block-readiness=false",
                "groovybase.fail-action=stay-unready", "test.fail=true");
        hooks().await("script-running");
        assertThat(readiness(context)).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);

        hooks().signal("proceed");
        awaitFinished(context);
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (readiness(context) != ReadinessState.REFUSING_TRAFFIC && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(readiness(context)).isEqualTo(ReadinessState.REFUSING_TRAFFIC);
        assertThat(context.isRunning()).isTrue();
        assertThat(exitCodes(context)).isEmpty();
        assertThat(health(context).getStatus()).isEqualTo(Status.DOWN);
    }

    @Test
    void failureWithExitAsksForShutdownWithTheExitCode() {
        script("V1__one.groovy", "throw new IllegalStateException('import failed')");

        ConfigurableApplicationContext context = start("groovybase.fail-action=exit");

        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
    }

    @Test
    void customTriggerEventStartsTheScriptsAndReadinessWaitsForIt() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start(
                "groovybase.trigger-event=cz.groovybase.testapp.DataLoadedEvent");

        // the application has started, but nothing ran yet and it is not ready
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.PENDING);
        assertThat(events(context)).isEmpty();
        assertThat(readiness(context)).isEqualTo(ReadinessState.REFUSING_TRAFFIC);
        assertThat(health(context).getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(health(context).getDetails()).containsEntry("state", "pending");

        context.publishEvent(new DataLoadedEvent(this));

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one");
        assertThat(readiness(context)).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);

        // the scripts are started once per application
        MigrationState afterFirst = state(context);
        context.publishEvent(new DataLoadedEvent(this));
        assertThat(state(context)).isSameAs(afterFirst);
        assertThat(events(context)).containsExactly("one");
    }

    @Test
    void triggerEventDoesNotHaveToBeAnApplicationEvent() {
        eventScript("V1__one.groovy", "one");
        ConfigurableApplicationContext context = start(
                "groovybase.trigger-event=cz.groovybase.testapp.PlainTriggerEvent", "groovybase.block-readiness=false");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.PENDING);
        assertThat(readiness(context)).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);

        context.publishEvent("some other payload");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.PENDING);

        context.publishEvent(new PlainTriggerEvent("data loaded"));
        // with block-readiness=false the scripts run on their own thread
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!state(context).phase().isFinished() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one");
    }

    @Test
    void healthIndicatorCanBeSwitchedOff() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start("management.health.groovybase.enabled=false");

        assertThat(context.containsBean("groovybaseHealthIndicator")).isFalse();
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
    }

    /**
     * The whole chain as Kubernetes sees it: probes over HTTP against a real web server while a
     * script is running, and after it has finished.
     */
    @Test
    void readinessProbeOverHttpFollowsTheScripts() throws Exception {
        script("V1__one.groovy", WAIT_FOR_TEST);
        int port = freePort();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ConfigurableApplicationContext> starting = pool.submit(() -> start(
                    "spring.main.web-application-type=servlet", "server.port=" + port,
                    "management.endpoint.health.probes.enabled=true", "management.endpoint.health.show-details=always"));
            hooks().await("script-running");

            HttpResponse<String> readinessWhileRunning = get(client, port, "/actuator/health/readiness");
            HttpResponse<String> livenessWhileRunning = get(client, port, "/actuator/health/liveness");
            HttpResponse<String> healthWhileRunning = get(client, port, "/actuator/health");
            assertThat(readinessWhileRunning.statusCode()).isEqualTo(503);
            assertThat(readinessWhileRunning.body()).contains("OUT_OF_SERVICE");
            assertThat(livenessWhileRunning.statusCode()).isEqualTo(200);
            assertThat(healthWhileRunning.statusCode()).isEqualTo(503);
            assertThat(healthWhileRunning.body()).contains("\"groovybase\"").contains("\"state\":\"running\"")
                    .contains("\"currentScript\":\"V1__one.groovy\"");

            hooks().signal("proceed");
            ConfigurableApplicationContext context = starting.get();

            HttpResponse<String> readinessAfter = get(client, port, "/actuator/health/readiness");
            HttpResponse<String> healthAfter = get(client, port, "/actuator/health");
            assertThat(readinessAfter.statusCode()).isEqualTo(200);
            assertThat(readinessAfter.body()).contains("\"status\":\"UP\"");
            assertThat(healthAfter.statusCode()).isEqualTo(200);
            assertThat(healthAfter.body()).contains("\"groovybase\"").contains("\"state\":\"ok\"");
            assertThat(events(context)).containsExactly("one");
        }
        finally {
            hooks().signal("proceed");
            pool.shutdownNow();
        }
    }

    @Test
    void readinessProbeOverHttpStaysDownAfterAFailureWithStayUnready() throws Exception {
        script("V1__one.groovy", "throw new IllegalStateException('import failed')");
        int port = freePort();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

        start("spring.main.web-application-type=servlet", "server.port=" + port,
                "management.endpoint.health.probes.enabled=true", "management.endpoint.health.show-details=always",
                "groovybase.fail-action=stay-unready");

        assertThat(get(client, port, "/actuator/health/readiness").statusCode()).isEqualTo(503);
        assertThat(get(client, port, "/actuator/health/liveness").statusCode()).isEqualTo(200);
        HttpResponse<String> health = get(client, port, "/actuator/health");
        assertThat(health.statusCode()).isEqualTo(503);
        assertThat(health.body()).contains("\"state\":\"failed\"").contains("\"failedScript\":\"V1__one.groovy\"");
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path)
            throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
