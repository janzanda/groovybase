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
        assertThat(changelogIds(context)).containsExactly("P:init-roles.groovy",
                "P:refresh-role-descriptions.groovy");
        Map<String, Object> row = changelogRow(context, "P:init-roles.groovy");
        assertThat(row.get("script_type")).isEqualTo("VERSIONED");
        assertThat(row).doesNotContainKey("script_version");
        assertThat(row.get("description")).isEqualTo("init-roles");
        assertThat(row.get("file_name")).isEqualTo("init-roles.groovy");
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
        eventScript("one.groovy", "one");
        eventScript("two.groovy", "two");
        repeatableEventScript("repeat.groovy", "repeat");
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
    void scriptAddedLaterIsExecutedOnTheNextStartWhereverTheMasterFileListsIt() {
        eventScript("one.groovy", "one");
        eventScript("ten.groovy", "ten");
        start().close();
        eventScriptBefore("ten.groovy", "nine.groovy", "nine");
        eventScript("eleven.groovy", "eleven");

        ConfigurableApplicationContext second = start();

        assertThat(events(second)).containsExactly("one", "ten", "nine", "eleven");
        assertThat(state(second).executed()).isEqualTo(2);
    }

    @Test
    void modifiedExecutedScriptFailsTheStart() {
        eventScript("one.groovy", "one");
        start().close();
        eventScript("one.groovy", "one, modified");
        eventScript("two.groovy", "two");

        ConfigurableApplicationContext second = start();

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state(second).failureKind()).isEqualTo(FailureKind.VALIDATION);
        assertThat(state(second).message()).contains("one.groovy");
        assertThat(exitCodes(second)).containsExactly(ExitCodes.VALIDATION_FAILED);
        assertThat(events(second)).containsExactly("one");
        assertThat(changelogIds(second)).containsExactly("P:one.groovy");
    }

    @Test
    void modifiedExecutedScriptIsToleratedWithChecksumMismatchWarn() {
        String original = "jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', 'one')\n";
        script("one.groovy", original);
        start().close();
        eventScript("one.groovy", "one, modified");
        eventScript("two.groovy", "two");

        ConfigurableApplicationContext second = start("groovybase.checksum-mismatch=warn");

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(second)).isEmpty();
        assertThat(events(second)).containsExactly("one", "two");
        assertThat(changelogRow(second, "P:one.groovy").get("checksum")).isEqualTo(Checksums.sha256(original));
    }

    @Test
    void lineEndingChangeOfAnExecutedScriptIsNotAModification() {
        script("one.groovy", "def message = 'one'\njdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', message)\n");
        start().close();
        script("one.groovy",
                "def message = 'one'\r\njdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', message)\r\n\r\n");

        ConfigurableApplicationContext second = start();

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(second)).containsExactly("one");
    }

    @Test
    void failedScriptIsRolledBackRecordedAndRetriedOnTheNextStart() {
        eventScript("one.groovy", "one");
        script("two.groovy", """
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('two, must be rolled back')")
                throw new IllegalStateException('role ADMIN is missing')
                """);
        eventScript("three.groovy", "three");

        ConfigurableApplicationContext first = start();

        assertThat(state(first).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state(first).failureKind()).isEqualTo(FailureKind.SCRIPT);
        assertThat(state(first).failedScript()).isEqualTo("two.groovy");
        assertThat(exitCodes(first)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(first)).containsExactly("one");
        assertThat(changelogIds(first)).containsExactly("P:one.groovy", "P:two.groovy");
        Map<String, Object> failed = changelogRow(first, "P:two.groovy");
        assertThat(failed.get("status")).isEqualTo("FAILED");
        assertThat(failed.get("error_message")).isEqualTo("java.lang.IllegalStateException: role ADMIN is missing");
        assertThat(jdbc(first).queryForObject("SELECT LOCKED_BY FROM GB_LOCK WHERE ID = 1", String.class)).isNull();
        first.close();

        // the same failing script again: retried, fails again
        ConfigurableApplicationContext second = start();
        assertThat(exitCodes(second)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(((Number) changelogRow(second, "P:two.groovy").get("exec_count")).intValue()).isEqualTo(2);
        assertThat(events(second)).containsExactly("one");
        second.close();

        // fixed script: no checksum complaint, it runs and so does the rest
        eventScript("two.groovy", "two");
        ConfigurableApplicationContext third = start();

        assertThat(state(third).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(third)).isEmpty();
        assertThat(events(third)).containsExactly("one", "two", "three");
        Map<String, Object> fixed = changelogRow(third, "P:two.groovy");
        assertThat(fixed.get("status")).isEqualTo("SUCCESS");
        assertThat(fixed.get("error_message")).isNull();
        assertThat(((Number) fixed.get("exec_count")).intValue()).isEqualTo(3);
    }

    @Test
    void changedRepeatableScriptIsExecutedAgainAtItsPlaceInTheMasterFile() {
        eventScript("one.groovy", "one");
        repeatableEventScript("refresh.groovy", "refresh 1");
        start().close();
        repeatableEventScript("refresh.groovy", "refresh 2");
        eventScript("two.groovy", "two");

        ConfigurableApplicationContext second = start();

        assertThat(events(second)).containsExactly("one", "refresh 1", "refresh 2", "two");
        assertThat(((Number) changelogRow(second, "P:refresh.groovy").get("exec_count")).intValue()).isEqualTo(2);
        second.close();

        ConfigurableApplicationContext third = start();
        assertThat(state(third).executed()).isZero();
        assertThat(events(third)).hasSize(4);
    }

    @Test
    void changelogEntryOfAScriptThatIsNoLongerListedIsKeptUntilItsDeletionIsAskedFor() {
        eventScript("one.groovy", "one");
        eventScript("two.groovy", "two");
        start().close();
        deleteScript("two.groovy");

        ConfigurableApplicationContext kept = start();
        assertThat(changelogIds(kept)).containsExactly("P:one.groovy", "P:two.groovy");
        kept.close();

        ConfigurableApplicationContext cleaned = start("groovybase.orphaned-entries=delete");
        assertThat(state(cleaned).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(changelogIds(cleaned)).containsExactly("P:one.groovy");
        assertThat(events(cleaned)).containsExactly("one", "two");
    }

    @Test
    void scriptWithoutTransactionKeepsItsWorkWhenItFails() {
        script("external.groovy", """
                // groovybase: transactional=false
                import org.springframework.transaction.support.TransactionSynchronizationManager
                jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)',
                        'tx=' + TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException('remote call failed')
                """);

        ConfigurableApplicationContext context = start();

        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(context)).containsExactly("tx=false");
        assertThat(changelogRow(context, "P:external.groovy").get("status")).isEqualTo("FAILED");
    }

    /**
     * Two application contexts on one database. The first one is held inside its first script until
     * the second one is demonstrably waiting for the lock, so the overlap does not depend on timing.
     */
    @Test
    void secondInstanceWaitsForTheLockAndThenFindsNothingToDo() throws Exception {
        script("slow.groovy", """
                import cz.groovybase.testapp.TestHooks

                def hooks = TestHooks.forId(env.getProperty('test.id'))
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
                hooks.record('V1 runs in instance ' + env.getProperty('test.instance'))
                hooks.signal('first-script-running')
                hooks.await('second-instance-waiting')
                """);
        eventScript("two.groovy", "two");
        repeatableEventScript("repeat.groovy", "repeat");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ConfigurableApplicationContext> a = pool.submit(() -> start("test.instance=a"));
            hooks().await("first-script-running");

            Future<ConfigurableApplicationContext> b = pool.submit(() -> start("test.instance=b"));
            awaitPhase("state:b", MigrationPhase.WAITING_FOR_LOCK);
            MigrationStateHolder stateOfA = hooks().exposed("state:a");
            assertThat(stateOfA.get().phase()).isEqualTo(MigrationPhase.RUNNING);
            assertThat(stateOfA.get().currentScript()).isEqualTo("slow.groovy");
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
        script("slow.groovy", """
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
