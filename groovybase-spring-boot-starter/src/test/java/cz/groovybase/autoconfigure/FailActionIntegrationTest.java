package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.runner.ChecksumMismatchException;
import cz.groovybase.runner.FailureKind;
import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.runner.MigrationResult;
import cz.groovybase.runner.MigrationStateHolder;
import cz.groovybase.testapp.DataLoadedEvent;

/**
 * {@code groovybase.fail-action=exception} and {@code error}: the failure of a run is thrown.
 * (The other two values are covered by {@code ReadinessIntegrationTest} and the life cycle tests.)
 */
@Timeout(120)
class FailActionIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    private static final String WAIT_THEN_FAIL = """
            import cz.groovybase.testapp.TestHooks

            def hooks = TestHooks.forId(env.getProperty('test.id'))
            hooks.signal('script-running')
            hooks.await('proceed')
            throw new IllegalStateException('import failed')
            """;

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    private void failingScripts() {
        eventScript("V1__one.groovy", "one");
        script("V2__two.groovy", """
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('two, must be rolled back')")
                throw new IllegalStateException('import failed')
                """);
        eventScript("V3__three.groovy", "three");
    }

    private void assertFailedRunWasRecordedAndTheContextIsClosed() {
        MigrationStateHolder state = hooks().exposed("state:default");
        assertThat(state.get().phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state.get().failedScript()).isEqualTo("V2__two.groovy");
        ConfigurableApplicationContext context = hooks().exposed("context:default");
        assertThat(context.isActive()).isFalse();
        assertThat(queryDatabase("SELECT MESSAGE FROM EVENTS ORDER BY ID")).containsExactly("one");
        assertThat(queryDatabase("SELECT SCRIPT_ID || '=' || STATUS FROM GB_CHANGELOG ORDER BY SCRIPT_ID"))
                .containsExactly("V:1=SUCCESS", "V:2=FAILED");
        assertThat(queryDatabase("SELECT COALESCE(LOCKED_BY, 'free') FROM GB_LOCK")).containsExactly("free");
    }

    private static void assertDescribesTheFailedScript(Throwable thrown, MigrationResult result) {
        assertThat(thrown).hasMessageContaining("groovybase failed (SCRIPT)").hasMessageContaining("V2__two.groovy")
                .hasMessageContaining("import failed");
        assertThat(thrown.getCause()).isExactlyInstanceOf(IllegalStateException.class).hasMessage("import failed");
        assertThat(((ExitCodeGenerator) thrown).getExitCode()).isEqualTo(ExitCodes.SCRIPT_FAILED);
        assertThat(result.failureKind()).isEqualTo(FailureKind.SCRIPT);
        assertThat(result.failedScript()).isEqualTo("V2__two.groovy");
        assertThat(result.executedScripts()).containsExactly("V1__one.groovy");
    }

    @Test
    void exceptionMakesTheStartupFailWithGroovyBaseFailedException() {
        failingScripts();

        Throwable thrown = catchThrowable(() -> start("groovybase.fail-action=exception"));

        assertThat(thrown).isExactlyInstanceOf(GroovyBaseFailedException.class);
        assertDescribesTheFailedScript(thrown, ((GroovyBaseFailedException) thrown).result());
        assertFailedRunWasRecordedAndTheContextIsClosed();
    }

    @Test
    void errorMakesTheStartupFailWithGroovyBaseFailedError() {
        failingScripts();

        Throwable thrown = catchThrowable(() -> start("groovybase.fail-action=error"));

        // SpringApplication.run wraps anything that is not a RuntimeException
        assertThat(thrown).isExactlyInstanceOf(IllegalStateException.class)
                .hasCauseExactlyInstanceOf(GroovyBaseFailedError.class);
        GroovyBaseFailedError error = (GroovyBaseFailedError) thrown.getCause();
        assertThat(error).isInstanceOf(Error.class);
        assertDescribesTheFailedScript(error, error.result());
        assertFailedRunWasRecordedAndTheContextIsClosed();
    }

    @Test
    void thrownFailureCarriesTheExitCodeOfItsKind() {
        eventScript("V1__one.groovy", "one");
        start("groovybase.fail-action=exception").close();
        eventScript("V1__one.groovy", "one, modified");

        Throwable thrown = catchThrowable(() -> start("groovybase.fail-action=exception"));

        assertThat(thrown).isExactlyInstanceOf(GroovyBaseFailedException.class)
                .hasMessageContaining("groovybase failed (VALIDATION)")
                .hasCauseInstanceOf(ChecksumMismatchException.class);
        assertThat(((GroovyBaseFailedException) thrown).getExitCode()).isEqualTo(ExitCodes.VALIDATION_FAILED);
    }

    @ParameterizedTest
    @ValueSource(strings = { "exception", "error" })
    void successfulRunThrowsNothing(String failAction) {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start("groovybase.fail-action=" + failAction);

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one");
        assertThat(context.getBean(ApplicationAvailability.class).getReadinessState())
                .isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(exitCodes(context)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "exception", "error" })
    void skippedRunIsNotAFailureAndThrowsNothing(String failAction) throws IOException {
        eventScript("V1__one.groovy", "one");
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        ConfigurableApplicationContext context = start("groovybase.fail-action=" + failAction,
                "groovybase.dependencies[0].type=tcp", "groovybase.dependencies[0].host=127.0.0.1",
                "groovybase.dependencies[0].port=" + closedPort,
                "groovybase.dependencies[0].retry.initial-interval=50ms", "groovybase.dependencies-timeout=300ms",
                "groovybase.dependencies-on-timeout=skip");

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SKIPPED);
        assertThat(events(context)).isEmpty();
        assertThat(context.getBean(ApplicationAvailability.class).getReadinessState())
                .isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
    }

    @ParameterizedTest
    @ValueSource(strings = { "exception", "error" })
    void withACustomTriggerEventTheFailureReachesThePublisherAndTheApplicationStaysUnready(String failAction) {
        failingScripts();
        ConfigurableApplicationContext context = start("groovybase.fail-action=" + failAction,
                "groovybase.trigger-event=cz.groovybase.testapp.DataLoadedEvent");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.PENDING);

        Throwable thrown = catchThrowable(() -> context.publishEvent(new DataLoadedEvent(this)));

        assertThat(thrown).isExactlyInstanceOf(
                failAction.equals("error") ? GroovyBaseFailedError.class : GroovyBaseFailedException.class);
        assertThat(((ExitCodeGenerator) thrown).getExitCode()).isEqualTo(ExitCodes.SCRIPT_FAILED);
        // the application was not started by this event, so it lives on, but it is not ready
        assertThat(context.isRunning()).isTrue();
        assertThat(exitCodes(context)).isEmpty();
        assertThat(context.getBean(ApplicationAvailability.class).getReadinessState())
                .isEqualTo(ReadinessState.REFUSING_TRAFFIC);
        assertThat(context.getBean("groovybaseHealthIndicator", HealthIndicator.class).health().getStatus())
                .isEqualTo(Status.DOWN);
        assertThat(events(context)).containsExactly("one");
        assertThat(changelogRow(context, "V:2").get("status")).isEqualTo("FAILED");
    }

    @ParameterizedTest
    @ValueSource(strings = { "exception", "error" })
    void inTheBackgroundTheFailureEndsTheRunnerThreadAndTakesReadinessAway(String failAction) throws Exception {
        script("V1__one.groovy", WAIT_THEN_FAIL);
        AtomicReference<Thread> failedThread = new AtomicReference<>();
        AtomicReference<Throwable> uncaught = new AtomicReference<>();
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            failedThread.set(thread);
            uncaught.set(throwable);
        });
        try {
            ConfigurableApplicationContext context = start("groovybase.block-readiness=false",
                    "groovybase.fail-action=" + failAction);
            hooks().await("script-running");
            ApplicationAvailability availability = context.getBean(ApplicationAvailability.class);
            assertThat(availability.getReadinessState()).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);

            hooks().signal("proceed");
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (uncaught.get() == null && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }

            assertThat(uncaught.get()).isExactlyInstanceOf(
                    failAction.equals("error") ? GroovyBaseFailedError.class : GroovyBaseFailedException.class);
            assertThat(failedThread.get().getName()).isEqualTo("groovybase-runner");
            assertThat(availability.getReadinessState()).isEqualTo(ReadinessState.REFUSING_TRAFFIC);
            assertThat(context.isRunning()).isTrue();
            assertThat(exitCodes(context)).isEmpty();
            assertThat(state(context).phase()).isEqualTo(MigrationPhase.FAILED);
        }
        finally {
            hooks().signal("proceed");
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }
}
