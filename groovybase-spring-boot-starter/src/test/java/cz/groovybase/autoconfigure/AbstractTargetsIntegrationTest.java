package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.routingapp.RoutingTestApplication;
import cz.groovybase.runner.FailureKind;
import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.runner.MigrationState;
import cz.groovybase.runner.MigrationStateHolder;

/**
 * {@link RoutingTestApplication}, started the way an application is started: three databases behind one
 * routing data source, and a {@code MigrationTargetProvider} bean that lists them. Everything else is
 * what the starter does on its own.
 */
@Timeout(180)
abstract class AbstractTargetsIntegrationTest extends AbstractRoutingIntegrationTest {

    private static final String FAILS_WHERE_TOLD = """
            jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('two')")
            if (target.name() == env.getProperty('test.fail-on')) {
                throw new IllegalStateException('boom on ' + target.name())
            }
            """;

    @Test
    void everyTargetGetsTheScriptsAChangelogAndALockOfItsOwn() {
        eventScript("one.groovy", "one");
        script("where.groovy", """
                import cz.groovybase.testapp.TestHooks
                import org.springframework.boot.availability.ApplicationAvailability

                def holder = jdbc.queryForObject('SELECT LOCKED_BY FROM GB_LOCK WHERE ID = 1', String)
                TestHooks.forId(env.getProperty('test.id')).record(target.name() + ': lock held=' + (holder != null)
                        + ' readiness=' + ctx.getBean(ApplicationAvailability).readinessState)
                jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', 'on ' + target.name())
                """);

        ConfigurableApplicationContext context = startWithTargets();

        assertThat(state(context).phase()).as(String.valueOf(state(context).message()))
                .isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(hooks().events()).containsExactly("a: lock held=true readiness=REFUSING_TRAFFIC",
                "b: lock held=true readiness=REFUSING_TRAFFIC", "c: lock held=true readiness=REFUSING_TRAFFIC");
        for (String name : List.of("a", "b", "c")) {
            assertThat(eventsOf(name)).containsExactly("one", "on " + name);
            assertThat(changelogOf(name)).containsExactly("P:one.groovy", "P:where.groovy");
            assertThat(query(name, "SELECT DISTINCT STATUS FROM GB_CHANGELOG")).containsExactly("SUCCESS");
            assertThat(query(name, "SELECT LOCKED_BY FROM GB_LOCK WHERE ID = 1")).containsExactly((String) null);
        }
        assertThat(state(context).executed()).isEqualTo(6);
        assertThat(state(context).planned()).isEqualTo(6);
        assertThat(targets(context).keySet()).containsExactly("a", "b", "c");
        assertThat(targets(context).values()).allSatisfy(target -> {
            assertThat(target.phase()).isEqualTo(MigrationPhase.SUCCEEDED);
            assertThat(target.executed()).isEqualTo(2);
        });
        assertThat(context.getBean(ApplicationAvailability.class).getReadinessState())
                .isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(health(context).getStatus()).isEqualTo(Status.UP);
        assertThat(health(context).getDetails()).containsEntry("state", "ok").containsEntry("executedScripts", 6);
        assertThat(healthOfTargets(context).keySet()).containsExactly("a", "b", "c");
        assertThat(healthOfTargets(context).values()).allSatisfy(target -> assertThat(target)
                .containsEntry("state", "ok").containsEntry("executedScripts", 2).containsEntry("plannedScripts", 2));
        assertThat(exitCodes(context)).isEmpty();
    }

    @Test
    void restartExecutesNothingAndAScriptAddedLaterRunsOnEveryTarget() {
        eventScript("one.groovy", "one");
        startWithTargets().close();

        ConfigurableApplicationContext second = startWithTargets();

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(second).executed()).isZero();

        second.close();
        eventScript("two.groovy", "two");
        ConfigurableApplicationContext third = startWithTargets();

        assertThat(state(third).executed()).isEqualTo(3);
        for (String name : List.of("a", "b", "c")) {
            assertThat(eventsOf(name)).containsExactly("one", "two");
            assertThat(query(name, "SELECT EXEC_COUNT FROM GB_CHANGELOG")).containsExactly("1", "1");
        }
    }

    @Test
    void failureOnOneTargetStopsTheRunAndTheNextStartPicksUpThere() {
        eventScript("one.groovy", "one");
        script("two.groovy", FAILS_WHERE_TOLD);

        ConfigurableApplicationContext failed = startWithTargets("test.fail-on=b");

        assertThat(exitCodes(failed)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(state(failed).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state(failed).failureKind()).isEqualTo(FailureKind.SCRIPT);
        assertThat(state(failed).failedScript()).isEqualTo("b: two.groovy");
        assertThat(state(failed).message()).startsWith("Target 'b' failed:").contains("boom on b")
                .endsWith("The scripts were not run on the targets behind it: c");
        assertThat(targets(failed).values()).extracting(MigrationState::phase).containsExactly(
                MigrationPhase.SUCCEEDED, MigrationPhase.FAILED, MigrationPhase.PENDING);
        assertThat(eventsOf("a")).containsExactly("one", "two");
        assertThat(eventsOf("b")).containsExactly("one");
        assertThat(query("b", "SELECT STATUS FROM GB_CHANGELOG WHERE SCRIPT_ID = 'P:two.groovy'"))
                .containsExactly("FAILED");
        assertThat(eventsOf("c")).isEmpty();
        assertThat(hasTable("c", "GB_CHANGELOG")).isFalse();
        assertThat(health(failed).getStatus()).isEqualTo(Status.DOWN);
        assertThat(health(failed).getDetails()).containsEntry("failure", "SCRIPT").containsEntry("failedScript",
                "b: two.groovy");
        assertThat(healthOfTargets(failed).get("a")).containsEntry("state", "ok");
        assertThat(healthOfTargets(failed).get("b")).containsEntry("state", "failed")
                .containsEntry("failedScript", "two.groovy");
        assertThat(healthOfTargets(failed).get("c")).containsEntry("state", "pending");

        failed.close();
        ConfigurableApplicationContext repaired = startWithTargets();

        assertThat(exitCodes(repaired)).isEmpty();
        assertThat(state(repaired).phase()).as(String.valueOf(state(repaired).message()))
                .isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(repaired).executed()).isEqualTo(3);
        for (String name : List.of("a", "b", "c")) {
            assertThat(eventsOf(name)).containsExactly("one", "two");
        }
        assertThat(query("b", "SELECT EXEC_COUNT FROM GB_CHANGELOG WHERE SCRIPT_ID = 'P:two.groovy'"))
                .containsExactly("2");
    }

    /**
     * The way of a script that fails on the second target and has to be repaired. The first target has
     * executed it, so its changed file is refused there, until the master file says that the checksum it
     * was executed with is valid.
     */
    @Test
    void scriptRepairedAfterItFailedOnOneTargetRunsWhereItHasNotSucceededOnceItsExecutedChecksumIsValid() {
        eventScript("one.groovy", "one");
        script("two.groovy", FAILS_WHERE_TOLD);
        startWithTargets("test.fail-on=b").close();
        String executed = query("a", "SELECT CHECKSUM FROM GB_CHANGELOG WHERE SCRIPT_ID = 'P:two.groovy'").get(0);

        eventScript("two.groovy", "two, repaired");
        ConfigurableApplicationContext refused = startWithTargets();

        assertThat(exitCodes(refused)).containsExactly(ExitCodes.VALIDATION_FAILED);
        assertThat(state(refused).failureKind()).isEqualTo(FailureKind.VALIDATION);
        assertThat(state(refused).message()).startsWith("Target 'a' failed:")
                .contains("two.groovy").contains("with checksum " + executed).contains("validChecksum=");
        assertThat(eventsOf("b")).containsExactly("one");

        refused.close();
        validChecksum("two.groovy", executed);
        ConfigurableApplicationContext repaired = startWithTargets();

        assertThat(exitCodes(repaired)).isEmpty();
        assertThat(state(repaired).phase()).as(String.valueOf(state(repaired).message()))
                .isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(repaired).executed()).isEqualTo(3);
        assertThat(eventsOf("a")).containsExactly("one", "two");
        assertThat(eventsOf("b")).containsExactly("one", "two, repaired");
        assertThat(eventsOf("c")).containsExactly("one", "two, repaired");
        // the changelog of the first target still says what was executed there
        assertThat(query("a", "SELECT CHECKSUM FROM GB_CHANGELOG WHERE SCRIPT_ID = 'P:two.groovy'"))
                .containsExactly(executed);
        assertThat(query("a", "SELECT EXEC_COUNT FROM GB_CHANGELOG WHERE SCRIPT_ID = 'P:two.groovy'"))
                .containsExactly("1");
        assertThat(query("b", "SELECT STATUS FROM GB_CHANGELOG WHERE SCRIPT_ID = 'P:two.groovy'"))
                .containsExactly("SUCCESS");

        repaired.close();
        ConfigurableApplicationContext again = startWithTargets();

        assertThat(state(again).phase()).as(String.valueOf(state(again).message()))
                .isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(again).executed()).isZero();
    }

    @Test
    void remainingTargetsAreRunAfterAFailureWhenThePropertySaysSo() {
        eventScript("one.groovy", "one");
        script("two.groovy", FAILS_WHERE_TOLD);

        ConfigurableApplicationContext context = startWithTargets("test.fail-on=b",
                "groovybase.targets.on-failure=continue");

        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(state(context).failedScript()).isEqualTo("b: two.groovy");
        assertThat(state(context).message()).doesNotContain("were not run");
        assertThat(targets(context).values()).extracting(MigrationState::phase).containsExactly(
                MigrationPhase.SUCCEEDED, MigrationPhase.FAILED, MigrationPhase.SUCCEEDED);
        assertThat(eventsOf("b")).containsExactly("one");
        assertThat(eventsOf("c")).containsExactly("one", "two");
    }

    @Test
    void runOnceRunsEveryTargetAndExitsWithTheCodeOfTheFailure() {
        eventScript("one.groovy", "one");
        script("two.groovy", FAILS_WHERE_TOLD);

        ConfigurableApplicationContext failed = startWithTargets("groovybase.mode=run-once", "test.fail-on=c");

        assertThat(exitCodes(failed)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(eventsOf("b")).containsExactly("one", "two");
        assertThat(eventsOf("c")).containsExactly("one");

        failed.close();
        ConfigurableApplicationContext repaired = startWithTargets("groovybase.mode=run-once");

        assertThat(exitCodes(repaired)).containsExactly(ExitCodes.OK);
        assertThat(eventsOf("c")).containsExactly("one", "two");
    }

    /**
     * Two instances started against the same databases. The second one is started while the first is
     * inside a script on the first target, and is let go on only once it is waiting for the lock there.
     */
    @Test
    void secondInstanceWaitsForTheLockOfATargetAndEveryScriptRunsOncePerTarget() throws Exception {
        script("slow.groovy", """
                import cz.groovybase.testapp.TestHooks

                def hooks = TestHooks.forId(env.getProperty('test.id'))
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('one')")
                hooks.record('slow runs on ' + target.name())
                if (target.name() == 'a') {
                    hooks.signal('first-script-running')
                    hooks.await('second-instance-waiting')
                }
                """);
        eventScript("two.groovy", "two");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ConfigurableApplicationContext> first = pool.submit(() -> startWithTargets("test.instance=a"));
            hooks().await("first-script-running");

            Future<ConfigurableApplicationContext> second = pool.submit(() -> startWithTargets("test.instance=b"));
            awaitPhaseOfTarget("state:b", "a", MigrationPhase.WAITING_FOR_LOCK);
            MigrationStateHolder stateOfFirst = hooks().exposed("state:a");
            assertThat(stateOfFirst.get().currentScript()).isEqualTo("a: slow.groovy");
            assertThat(second.isDone()).isFalse();

            hooks().signal("second-instance-waiting");
            ConfigurableApplicationContext contextOfFirst = first.get();
            ConfigurableApplicationContext contextOfSecond = second.get();

            assertThat(state(contextOfFirst).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
            assertThat(state(contextOfSecond).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
            assertThat(state(contextOfFirst).executed() + state(contextOfSecond).executed()).isEqualTo(6);
            assertThat(hooks().events()).containsExactly("slow runs on a", "slow runs on b", "slow runs on c");
            for (String name : List.of("a", "b", "c")) {
                assertThat(eventsOf(name)).containsExactly("one", "two");
                assertThat(query(name, "SELECT EXEC_COUNT FROM GB_CHANGELOG")).containsExactly("1", "1");
                assertThat(query(name, "SELECT LOCKED_BY FROM GB_LOCK WHERE ID = 1")).containsExactly((String) null);
            }
            assertThat(exitCodes(contextOfFirst)).isEmpty();
            assertThat(exitCodes(contextOfSecond)).isEmpty();
        }
        finally {
            hooks().signal("second-instance-waiting");
            pool.shutdownNow();
        }
    }

    private void awaitPhaseOfTarget(String exposedName, String target, MigrationPhase phase)
            throws InterruptedException {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            MigrationStateHolder holder = hooks().exposed(exposedName);
            if (holder != null && holder.targets().containsKey(target)
                    && holder.targets().get(target).phase() == phase) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Target " + target + " of " + exposedName + " did not reach " + phase + " within 60 s");
    }

    @Test
    void withoutTheProviderBeanTheStoreIsTheDataSourceOfTheApplication() {
        script("one.groovy", "// groovybase: transactional=false\nassert !binding.hasVariable('target')\n");

        // The only DataSource of this application leads nowhere at startup, so the run cannot even take its lock.
        ConfigurableApplicationContext context = startWithTargets("test.targets=false");

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.FAILED);
        assertThat(state(context).failureKind()).isEqualTo(FailureKind.ERROR);
        assertThat(targets(context)).isEmpty();
        assertThat(health(context).getDetails()).doesNotContainKey("targets");
        assertThat(hasTable("a", "GB_LOCK")).isFalse();
    }

    @Test
    void applicationWithTargetsAndALockOfItsOwnDoesNotStart() {
        eventScript("one.groovy", "one");

        assertThatThrownBy(() -> startWithTargets("test.own-lock=true"))
                .hasRootCauseInstanceOf(IllegalStateException.class).rootCause()
                .hasMessageContaining("a MigrationTargetProvider bean and a MigrationLock bean of its own (ownLock)");

        assertThat(eventsOf("a")).isEmpty();
        assertThat(hasTable("a", "GB_LOCK")).isFalse();
    }

    @Test
    void applicationWithTargetsAndALockOfItsOwnNamedAsTheOneOfGroovybaseDoesNotStart() {
        eventScript("one.groovy", "one");

        assertThatThrownBy(() -> startWithTargets("test.own-lock=same-name"))
                .hasRootCauseInstanceOf(IllegalStateException.class).rootCause().hasMessageContaining(
                        "a MigrationTargetProvider bean and a MigrationLock bean of its own (groovyBaseMigrationLock)");

        assertThat(eventsOf("a")).isEmpty();
        assertThat(hasTable("a", "GB_LOCK")).isFalse();
    }

    @Test
    void applicationWithTargetsAndAChangelogOfItsOwnDoesNotStart() {
        eventScript("one.groovy", "one");

        assertThatThrownBy(() -> startWithTargets("test.own-changelog=true"))
                .hasRootCauseInstanceOf(IllegalStateException.class).rootCause().hasMessageContaining(
                        "a MigrationTargetProvider bean and a ChangelogRepository bean of its own (ownChangelog)");

        assertThat(eventsOf("a")).isEmpty();
        assertThat(hasTable("a", "GB_CHANGELOG")).isFalse();
    }

    @Test
    void applicationWithTargetsAndAStoreOfItsOwnDoesNotStart() {
        eventScript("one.groovy", "one");

        assertThatThrownBy(() -> startWithTargets("test.own-store=true"))
                .hasRootCauseInstanceOf(IllegalStateException.class).rootCause().hasMessageContaining(
                        "a MigrationTargetProvider bean and a GroovyBaseStore bean of its own (ownStore)");

        assertThat(eventsOf("a")).isEmpty();
        assertThat(hasTable("a", "GB_CHANGELOG")).isFalse();
    }

    @Test
    void applicationWithTargetsAndARunnerOfItsOwnThatWasCreatedWithoutThemDoesNotStart() {
        eventScript("one.groovy", "one");

        // thrown by the trigger itself, so there is no exception of a bean around it
        assertThatThrownBy(() -> startWithTargets("test.own-runner=true")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has a MigrationTargetProvider bean (migrationTargets), but the"
                        + " GroovyBaseRunner bean (ownRunner) was created without it");

        for (String name : List.of("a", "b", "c")) {
            assertThat(eventsOf(name)).isEmpty();
            assertThat(hasTable(name, "GB_LOCK")).isFalse();
        }
    }

    @Test
    void runnerOfTheApplicationThatWasCreatedWithTheTargetsRunsThem() {
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = startWithTargets("test.own-runner=with-targets");

        assertThat(state(context).phase()).as(String.valueOf(state(context).message()))
                .isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(hooks().events()).containsExactly("the runner of the application");
        assertThat(targets(context).keySet()).containsExactly("a", "b", "c");
        for (String name : List.of("a", "b", "c")) {
            assertThat(eventsOf(name)).containsExactly("one");
            assertThat(changelogOf(name)).containsExactly("P:one.groovy");
        }
        assertThat(exitCodes(context)).isEmpty();
    }

    @Test
    void applicationWithTargetsAndAStoreThatIsNotItsDatabasesDoesNotStart() {
        eventScript("one.groovy", "one");

        assertThatThrownBy(() -> startWithTargets("groovybase.store=local"))
                .hasRootCauseInstanceOf(IllegalStateException.class).rootCause()
                .hasMessageContaining("a MigrationTargetProvider bean and groovybase.store=local");

        assertThat(eventsOf("a")).isEmpty();
    }
}
