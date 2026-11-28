package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.testapp.DataLoadedEvent;
import cz.groovybase.testapp.TestApplication;

/**
 * Mode {@code run-once}: the same application started as a job. The first group of tests runs in the
 * test JVM with the exit code recorded; the second group starts a real JVM and checks the exit code
 * of the process.
 */
@Timeout(180)
class RunOnceIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    /** Lets Spring Boot decide the application type: the test application has a web server on its classpath. */
    private static final String DEDUCE_WEB = "spring.main.web-application-type=";

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    @Test
    void sameApplicationStartsAWebServerInAutoMode() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start(DEDUCE_WEB, "server.port=0");

        assertThat(context).isInstanceOf(WebServerApplicationContext.class);
        assertThat(((WebServerApplicationContext) context).getWebServer().getPort()).isPositive();
        assertThat(exitCodes(context)).isEmpty();
        assertThat(events(context)).containsExactly("one");
    }

    @Test
    void runOnceStartsWithoutAWebServerRunsTheScriptsAndExitsWithZero() {
        eventScript("V1__one.groovy", "one");
        eventScript("V2__two.groovy", "two");

        ConfigurableApplicationContext context = start(DEDUCE_WEB, "server.port=0", "groovybase.mode=run-once");

        assertThat(context).isNotInstanceOf(WebServerApplicationContext.class);
        assertThat(exitCodes(context)).containsExactly(ExitCodes.OK);
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one", "two");
    }

    @Test
    void runOnceModeCanComeFromAProfile() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start(DEDUCE_WEB, "server.port=0", "spring.profiles.active=migrate");

        assertThat(context).isNotInstanceOf(WebServerApplicationContext.class);
        assertThat(exitCodes(context)).containsExactly(ExitCodes.OK);
        assertThat(events(context)).containsExactly("one");
    }

    @Test
    void runOnceExecutesTheScriptsExactlyOnce() {
        script("V1__one.groovy", """
                import cz.groovybase.testapp.TestHooks
                TestHooks.forId(env.getProperty('test.id')).record('V1 executed')
                """);

        ConfigurableApplicationContext context = start("groovybase.mode=run-once");

        assertThat(hooks().events()).containsExactly("V1 executed");
        assertThat(exitCodes(context)).containsExactly(ExitCodes.OK);
        assertThat(((Number) changelogRow(context, "V:1").get("exec_count")).intValue()).isEqualTo(1);
    }

    @Test
    void runOnceDoesNotWaitForACustomTriggerEvent() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start("groovybase.mode=run-once",
                "groovybase.trigger-event=cz.groovybase.testapp.DataLoadedEvent");

        assertThat(exitCodes(context)).containsExactly(ExitCodes.OK);
        assertThat(events(context)).containsExactly("one");

        context.publishEvent(new DataLoadedEvent(this));
        assertThat(exitCodes(context)).containsExactly(ExitCodes.OK);
        assertThat(events(context)).containsExactly("one");
    }

    @Test
    void runOnceReportsAFailedScriptWithExitCodeOne() {
        eventScript("V1__one.groovy", "one");
        script("V2__two.groovy", "throw new IllegalStateException('import failed')");

        ConfigurableApplicationContext context = start("groovybase.mode=run-once");

        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(changelogRow(context, "V:2").get("status")).isEqualTo("FAILED");
    }

    @ParameterizedTest
    @ValueSource(strings = { "exit", "stay-unready", "exception", "error" })
    void runOnceIgnoresFailActionAndAlwaysExits(String failAction) {
        script("V1__one.groovy", "throw new IllegalStateException('import failed')");

        ConfigurableApplicationContext context = start("groovybase.mode=run-once",
                "groovybase.fail-action=" + failAction);

        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(context.isRunning()).isTrue();
    }

    @Test
    void runOnceReportsAModifiedScriptWithExitCodeTwo() {
        eventScript("V1__one.groovy", "one");
        start("groovybase.mode=run-once").close();
        eventScript("V1__one.groovy", "one, modified");

        ConfigurableApplicationContext context = start("groovybase.mode=run-once");

        assertThat(exitCodes(context)).containsExactly(ExitCodes.VALIDATION_FAILED);
    }

    @Test
    void runOnceReportsUnavailableDependencyWithExitCodeThreeOrZeroWhenSkipping() throws IOException {
        eventScript("V1__one.groovy", "one");
        int closedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        String[] dependency = { "groovybase.mode=run-once", "groovybase.dependencies[0].type=tcp",
                "groovybase.dependencies[0].host=127.0.0.1", "groovybase.dependencies[0].port=" + closedPort,
                "groovybase.dependencies[0].retry.initial-interval=50ms", "groovybase.dependencies-timeout=300ms" };

        ConfigurableApplicationContext failing = start(dependency);
        assertThat(exitCodes(failing)).containsExactly(ExitCodes.DEPENDENCY_TIMEOUT);
        assertThat(events(failing)).isEmpty();
        failing.close();

        String[] skipping = Arrays.copyOf(dependency, dependency.length + 1);
        skipping[dependency.length] = "groovybase.dependencies-on-timeout=skip";
        ConfigurableApplicationContext skipped = start(skipping);
        assertThat(exitCodes(skipped)).containsExactly(ExitCodes.OK);
        assertThat(state(skipped).phase()).isEqualTo(MigrationPhase.SKIPPED);
        assertThat(events(skipped)).isEmpty();
    }

    @Test
    void applicationStartedAfterTheJobFindsNothingToDo() {
        eventScript("V1__one.groovy", "one");
        start("groovybase.mode=run-once").close();

        ConfigurableApplicationContext application = start();

        assertThat(state(application).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(application).executed()).isZero();
        assertThat(events(application)).containsExactly("one");
        assertThat(exitCodes(application)).isEmpty();
    }

    // ---- a real JVM: the exit code of the process ----

    private static final String CREATE_AND_INSERT = """
            jdbc.execute('CREATE TABLE IF NOT EXISTS EVENTS (MESSAGE VARCHAR(200))')
            jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
            """;

    @Test
    void realProcessInRunOnceModeExitsWithZeroAfterASuccessfulRun() throws Exception {
        script("V1__one.groovy", CREATE_AND_INSERT);

        ProcessResult result = runProcess("--groovybase.mode=run-once", "--server.port=0");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("run-once finished with exit code 0").doesNotContain("Tomcat started");
        assertThat(result.query("SELECT MESSAGE FROM EVENTS")).containsExactly("one");
        assertThat(result.query("SELECT STATUS FROM GB_CHANGELOG")).containsExactly("SUCCESS");
        assertThat(result.query("SELECT COALESCE(LOCKED_BY, 'free') FROM GB_LOCK")).containsExactly("free");
    }

    @Test
    void realProcessInRunOnceModeExitsWithOneAfterAFailedScript() throws Exception {
        script("V1__one.groovy", CREATE_AND_INSERT);
        script("V2__two.groovy", "throw new IllegalStateException('import failed')");

        // the mode comes from the environment this time, as it would in a container
        ProcessResult result = runProcess(Map.of("GROOVYBASE_MODE", "run-once"), entry -> true, "--server.port=0");

        assertThat(result.exitCode()).as(result.output()).isEqualTo(1);
        assertThat(result.output()).contains("import failed").doesNotContain("Tomcat started");
        assertThat(result.query("SELECT STATUS FROM GB_CHANGELOG ORDER BY SCRIPT_ID")).containsExactly("SUCCESS",
                "FAILED");
    }

    @Test
    void realProcessInAutoModeIsShutDownWithExitCodeWhenAScriptFails() throws Exception {
        script("V1__one.groovy", "throw new IllegalStateException('import failed')");

        // a web application would keep running forever if fail-action=exit did not end it
        ProcessResult result = runProcess("--server.port=0");

        assertThat(result.exitCode()).as(result.output()).isEqualTo(1);
        assertThat(result.output()).contains("Tomcat started").contains("shutting the application down");
        assertThat(result.query("SELECT STATUS FROM GB_CHANGELOG")).containsExactly("FAILED");
    }

    /**
     * fail-action=exception and error end a standard {@code main} through Spring Boot's own handling
     * of a failed startup. The run fails on an unavailable dependency, whose exit code (3) cannot be
     * mistaken for the exit code 1 the JVM uses for any uncaught exception.
     */
    @ParameterizedTest
    @CsvSource({ "exception, GroovyBaseFailedException", "error, GroovyBaseFailedError" })
    void realProcessWithFailActionExceptionOrErrorFailsToStartWithTheExitCodeOfTheFailure(String failAction,
            String thrownType) throws Exception {
        script("V1__one.groovy", CREATE_AND_INSERT);
        int closedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        ProcessResult result = runProcess("--server.port=0", "--groovybase.fail-action=" + failAction,
                "--groovybase.dependencies[0].type=tcp", "--groovybase.dependencies[0].host=127.0.0.1",
                "--groovybase.dependencies[0].port=" + closedPort,
                "--groovybase.dependencies[0].retry.initial-interval=50ms", "--groovybase.dependencies-timeout=300ms");

        assertThat(result.exitCode()).as(result.output()).isEqualTo(ExitCodes.DEPENDENCY_TIMEOUT);
        assertThat(result.output()).contains("Tomcat started").contains("Application run failed")
                .contains(thrownType).contains("groovybase failed (DEPENDENCY_TIMEOUT)");
        // nothing was executed, the tables were never created
        assertThat(result.query("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME IN"
                + " ('GB_CHANGELOG', 'GB_LOCK', 'EVENTS')")).containsExactly("0");
    }

    /**
     * The health indicator is optional: without Actuator (and the health module) on the classpath
     * the application must start and run the scripts all the same.
     */
    @Test
    void realProcessWithoutActuatorOnTheClasspathRunsTheScripts() throws Exception {
        script("V1__one.groovy", CREATE_AND_INSERT);

        ProcessResult result = runProcess(Map.of(),
                entry -> !entry.contains("actuator") && !entry.contains("spring-boot-health")
                        && !entry.contains("micrometer"),
                "--groovybase.mode=run-once");

        assertThat(result.classpath()).doesNotContain("spring-boot-health").doesNotContain("actuator");
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.query("SELECT STATUS FROM GB_CHANGELOG")).containsExactly("SUCCESS");
    }

    private ProcessResult runProcess(String... arguments) throws IOException, InterruptedException {
        return runProcess(Map.of(), entry -> true, arguments);
    }

    private ProcessResult runProcess(Map<String, String> environment, Predicate<String> classpathFilter,
            String... arguments) throws IOException, InterruptedException {
        String classpath = Arrays
                .stream(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"))
                        .split(File.pathSeparator))
                .filter(classpathFilter).collect(Collectors.joining(File.pathSeparator));
        Path workDir = Files.createTempDirectory(this.scriptDir, "process");
        String jdbcUrl = "jdbc:h2:file:" + workDir.resolve("db").toAbsolutePath();
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-cp");
        command.add(classpath);
        command.add(TestApplication.class.getName());
        command.add("--test.exit=real");
        command.add("--spring.datasource.url=" + jdbcUrl);
        command.add("--spring.datasource.username=sa");
        command.add("--groovybase.locations=" + this.scriptDir.toUri() + "*.groovy");
        command.add("--logging.level.root=WARN");
        command.add("--logging.level.cz.groovybase=INFO");
        command.add("--logging.level.org.springframework.boot.tomcat=INFO");
        command.add("--spring.main.banner-mode=off");
        command.addAll(List.of(arguments));
        File output = workDir.resolve("output.log").toFile();
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output);
        builder.environment().putAll(environment);
        Process process = builder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("The process did not exit within 120 s:\n" + Files.readString(output.toPath()));
        }
        return new ProcessResult(process.exitValue(), Files.readString(output.toPath()), jdbcUrl, classpath);
    }

    private record ProcessResult(int exitCode, String output, String jdbcUrl, String classpath) {

        List<String> query(String sql) throws SQLException {
            List<String> values = new ArrayList<>();
            try (Connection connection = DriverManager.getConnection(this.jdbcUrl, "sa", "");
                    Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery(sql)) {
                while (rows.next()) {
                    values.add(rows.getString(1));
                }
            }
            return values;
        }
    }
}
