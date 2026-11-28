package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.runner.FailureKind;
import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.runner.MigrationStateHolder;
import cz.groovybase.script.Checksums;

/**
 * The life cycle of scripts across application starts, verified on every supported database.
 */
@Timeout(180)
abstract class AbstractLifecycleIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    @Test
    void sampleScriptsFromTheClasspathUseABeanAndWriteData() {
        ConfigurableApplicationContext context = startApplication(false);

        List<Map<String, Object>> roles = jdbc(context)
                .queryForList("SELECT NAME AS \"name\", DESCRIPTION AS \"description\" FROM APP_ROLE ORDER BY NAME");
        assertThat(roles).containsExactly(Map.of("name", "ADMIN", "description", "Hello, ADMIN!"),
                Map.of("name", "EDITOR", "description", "Hello, EDITOR!"),
                Map.of("name", "READER", "description", "Hello, READER!"));
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(context).executed()).isEqualTo(2);
        assertThat(changelogIds(context)).containsExactly("R:refresh-role-descriptions", "V:1");
        Map<String, Object> row = changelogRow(context, "V:1");
        assertThat(row.get("script_type")).isEqualTo("VERSIONED");
        assertThat(row.get("script_version")).isEqualTo("001");
        assertThat(row.get("description")).isEqualTo("init-roles");
        assertThat(row.get("file_name")).isEqualTo("V001__init-roles.groovy");
        assertThat((String) row.get("checksum")).matches("[0-9a-f]{64}");
        assertThat(row.get("status")).isEqualTo("SUCCESS");
        assertThat(row.get("error_message")).isNull();
        assertThat(row.get("executed_at")).isNotNull();
        assertThat(((Number) row.get("duration_ms")).longValue()).isNotNegative();
        assertThat((String) row.get("executed_by")).isNotBlank();
        assertThat(((Number) row.get("exec_count")).intValue()).isEqualTo(1);
        assertThat(jdbc(context).queryForObject("SELECT LOCKED_BY FROM GB_LOCK WHERE ID = 1", String.class)).isNull();
        assertThat(context.getBean(ApplicationAvailability.class).getReadinessState())
                .isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(exitCodes(context)).isEmpty();
    }

    @Test
    void restartDoesNotExecuteScriptsAgain() {
        eventScript("V1__one.groovy", "one");
        eventScript("V2__two.groovy", "two");
        eventScript("R__repeat.groovy", "repeat");
        ConfigurableApplicationContext first = start();
        assertThat(state(first).executed()).isEqualTo(3);
        first.close();

        ConfigurableApplicationContext second = start();

        assertThat(events(second)).containsExactly("one", "two", "repeat");
        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(second).executed()).isZero();
        assertThat(state(second).planned()).isZero();
        assertThat(jdbc(second).queryForList("SELECT EXEC_COUNT FROM GB_CHANGELOG", Integer.class))
                .containsExactly(1, 1, 1);
    }

    @Test
    void scriptAddedLaterIsExecutedOnTheNextStartInVersionOrder() {
        eventScript("V1__one.groovy", "one");
        eventScript("V10__ten.groovy", "ten");
        start().close();
        eventScript("V9__nine.groovy", "nine");
        eventScript("V11__eleven.groovy", "eleven");

        ConfigurableApplicationContext second = start();

        assertThat(events(second)).containsExactly("one", "ten", "nine", "eleven");
        assertThat(state(second).executed()).isEqualTo(2);
    }

    @Test
    void modifiedExecutedScriptFailsTheStart() {
        eventScript("V1__one.groovy", "one");
        start().close();
        eventScript("V1__one.groovy", "one, modified");
        eventScript("V2__two.groovy", "two");

        ConfigurableApplicationContext second = start();

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state(second).failureKind()).isEqualTo(FailureKind.VALIDATION);
        assertThat(state(second).message()).contains("V1__one.groovy");
        assertThat(exitCodes(second)).containsExactly(ExitCodes.VALIDATION_FAILED);
        assertThat(events(second)).containsExactly("one");
        assertThat(changelogIds(second)).containsExactly("V:1");
    }

    @Test
    void modifiedExecutedScriptIsToleratedWithChecksumMismatchWarn() {
        String original = "jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', 'one')\n";
        script("V1__one.groovy", original);
        start().close();
        eventScript("V1__one.groovy", "one, modified");
        eventScript("V2__two.groovy", "two");

        ConfigurableApplicationContext second = start("groovybase.checksum-mismatch=warn");

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(second)).isEmpty();
        assertThat(events(second)).containsExactly("one", "two");
        assertThat(changelogRow(second, "V:1").get("checksum")).isEqualTo(Checksums.sha256(original));
    }

    @Test
    void lineEndingChangeOfAnExecutedScriptIsNotAModification() {
        script("V1__one.groovy", "def message = 'one'\njdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', message)\n");
        start().close();
        script("V1__one.groovy",
                "def message = 'one'\r\njdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', message)\r\n\r\n");

        ConfigurableApplicationContext second = start();

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(second)).containsExactly("one");
    }

    @Test
    void failedScriptIsRolledBackRecordedAndRetriedOnTheNextStart() {
        eventScript("V1__one.groovy", "one");
        script("V2__two.groovy", """
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('two, must be rolled back')")
                throw new IllegalStateException('role ADMIN is missing')
                """);
        eventScript("V3__three.groovy", "three");

        ConfigurableApplicationContext first = start();

        assertThat(state(first).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state(first).failureKind()).isEqualTo(FailureKind.SCRIPT);
        assertThat(state(first).failedScript()).isEqualTo("V2__two.groovy");
        assertThat(exitCodes(first)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(first)).containsExactly("one");
        assertThat(changelogIds(first)).containsExactly("V:1", "V:2");
        Map<String, Object> failed = changelogRow(first, "V:2");
        assertThat(failed.get("status")).isEqualTo("FAILED");
        assertThat(failed.get("error_message")).isEqualTo("java.lang.IllegalStateException: role ADMIN is missing");
        assertThat(jdbc(first).queryForObject("SELECT LOCKED_BY FROM GB_LOCK WHERE ID = 1", String.class)).isNull();
        first.close();

        // the same failing script again: retried, fails again
        ConfigurableApplicationContext second = start();
        assertThat(exitCodes(second)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(((Number) changelogRow(second, "V:2").get("exec_count")).intValue()).isEqualTo(2);
        assertThat(events(second)).containsExactly("one");
        second.close();

        // fixed script: no checksum complaint, it runs and so does the rest
        eventScript("V2__two.groovy", "two");
        ConfigurableApplicationContext third = start();

        assertThat(state(third).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(third)).isEmpty();
        assertThat(events(third)).containsExactly("one", "two", "three");
        Map<String, Object> fixed = changelogRow(third, "V:2");
        assertThat(fixed.get("status")).isEqualTo("SUCCESS");
        assertThat(fixed.get("error_message")).isNull();
        assertThat(((Number) fixed.get("exec_count")).intValue()).isEqualTo(3);
    }

    @Test
    void changedRepeatableScriptIsExecutedAgainAfterVersionedScripts() {
        eventScript("V1__one.groovy", "one");
        eventScript("R__refresh.groovy", "refresh 1");
        start().close();
        eventScript("R__refresh.groovy", "refresh 2");
        eventScript("V2__two.groovy", "two");

        ConfigurableApplicationContext second = start();

        assertThat(events(second)).containsExactly("one", "refresh 1", "two", "refresh 2");
        assertThat(((Number) changelogRow(second, "R:refresh").get("exec_count")).intValue()).isEqualTo(2);
        second.close();

        ConfigurableApplicationContext third = start();
        assertThat(state(third).executed()).isZero();
        assertThat(events(third)).hasSize(4);
    }

    @Test
    void scriptWithoutTransactionKeepsItsWorkWhenItFails() {
        script("V1__external.groovy", """
                // groovybase: transactional=false
                import org.springframework.transaction.support.TransactionSynchronizationManager
                jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)',
                        'tx=' + TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException('remote call failed')
                """);

        ConfigurableApplicationContext context = start();

        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(context)).containsExactly("tx=false");
        assertThat(changelogRow(context, "V:1").get("status")).isEqualTo("FAILED");
    }

    /**
     * Two application contexts on one database. The first one is held inside its first script until
     * the second one is demonstrably waiting for the lock, so the overlap does not depend on timing.
     */
    @Test
    void secondInstanceWaitsForTheLockAndThenFindsNothingToDo() throws Exception {
        script("V1__slow.groovy", """
                import cz.groovybase.testapp.TestHooks

                def hooks = TestHooks.forId(env.getProperty('test.id'))
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
                hooks.record('V1 runs in instance ' + env.getProperty('test.instance'))
                hooks.signal('first-script-running')
                hooks.await('second-instance-waiting')
                """);
        eventScript("V2__two.groovy", "two");
        eventScript("R__repeat.groovy", "repeat");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ConfigurableApplicationContext> a = pool.submit(() -> start("test.instance=a"));
            hooks().await("first-script-running");

            Future<ConfigurableApplicationContext> b = pool.submit(() -> start("test.instance=b"));
            awaitPhase("state:b", MigrationPhase.WAITING_FOR_LOCK);
            MigrationStateHolder stateOfA = hooks().exposed("state:a");
            assertThat(stateOfA.get().phase()).isEqualTo(MigrationPhase.RUNNING);
            assertThat(stateOfA.get().currentScript()).isEqualTo("V1__slow.groovy");
            assertThat(a.isDone()).isFalse();
            assertThat(b.isDone()).isFalse();

            hooks().signal("second-instance-waiting");
            ConfigurableApplicationContext first = a.get();
            ConfigurableApplicationContext second = b.get();

            assertThat(hooks().events()).containsExactly("V1 runs in instance a");
            assertThat(events(first)).containsExactly("one", "two", "repeat");
            assertThat(state(first).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
            assertThat(state(first).executed()).isEqualTo(3);
            assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
            assertThat(state(second).executed()).isZero();
            assertThat(jdbc(first).queryForList("SELECT EXEC_COUNT FROM GB_CHANGELOG", Integer.class))
                    .containsExactly(1, 1, 1);
            assertThat(jdbc(first).queryForList("SELECT DISTINCT EXECUTED_BY FROM GB_CHANGELOG", String.class))
                    .hasSize(1);
            assertThat(jdbc(first).queryForObject("SELECT LOCKED_BY FROM GB_LOCK WHERE ID = 1", String.class))
                    .isNull();
            assertThat(exitCodes(first)).isEmpty();
            assertThat(exitCodes(second)).isEmpty();
        }
        finally {
            hooks().signal("second-instance-waiting");
            pool.shutdownNow();
        }
    }

    @Test
    void secondInstanceGivesUpWhenTheLockIsNotReleasedInTime() throws Exception {
        script("V1__slow.groovy", """
                import cz.groovybase.testapp.TestHooks

                def hooks = TestHooks.forId(env.getProperty('test.id'))
                hooks.signal('first-script-running')
                hooks.await('second-instance-gave-up')
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
                """);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            Future<ConfigurableApplicationContext> a = pool.submit(() -> start("test.instance=a"));
            hooks().await("first-script-running");

            ConfigurableApplicationContext second = start("test.instance=b", "groovybase.lock-timeout=1s");

            assertThat(state(second).phase()).isEqualTo(MigrationPhase.FAILED);
            assertThat(state(second).failureKind()).isEqualTo(FailureKind.LOCK_TIMEOUT);
            assertThat(exitCodes(second)).containsExactly(ExitCodes.LOCK_TIMEOUT);
            assertThat(events(second)).isEmpty();

            hooks().signal("second-instance-gave-up");
            ConfigurableApplicationContext first = a.get();
            assertThat(state(first).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
            assertThat(events(first)).containsExactly("one");
        }
        finally {
            hooks().signal("second-instance-gave-up");
            pool.shutdownNow();
        }
    }

    private void awaitPhase(String exposedName, MigrationPhase phase) throws InterruptedException {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            MigrationStateHolder holder = hooks().exposed(exposedName);
            if (holder != null && holder.get().phase() == phase) {
                return;
            }
            Thread.sleep(20);
        }
        MigrationStateHolder holder = hooks().exposed(exposedName);
        throw new AssertionError(exposedName + " did not reach " + phase + " within 60 s, it is "
                + (holder != null ? holder.get().phase() : "not started"));
    }
}
