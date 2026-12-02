package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.script.ScriptValidationException;
import cz.groovybase.testapp.DataLoadedEvent;

/**
 * What the trigger needs and when. It is an application listener, and Spring creates the listeners
 * for the first event that is published, which may be long before the application is ready.
 */
@Timeout(120)
class TriggerIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    @Test
    void eventPublishedWhileTheContextIsBuiltCreatesTheTriggerWithoutTheRunnerAndItsDatabase() {
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = start("test.early-event=true");

        assertThat(hooks().events()).containsExactlyInAnyOrder("trigger created=true", "runner created=false",
                "store created=false", "script support created=false", "transaction manager created=false",
                "data source created=false");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one");
    }

    /**
     * Everything but groovybase is created lazily here, so what exists when the trigger event arrives is
     * what somebody asked for while the application was starting. The data source is not in the list:
     * with Spring Boot Actuator on the class path it is created by then anyway, for the health indicators
     * and the metrics. What groovybase would ask it from is its store.
     */
    @Test
    void groovybaseAsksForNothingOfThePersistenceBeforeTheTriggerEvent() {
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = start("spring.main.lazy-initialization=true",
                "test.only-groovybase-eager=true", "test.early-event=true", "test.before-trigger-probe=true");

        assertThat(hooks().events()).contains("before the trigger event: trigger created=true",
                "before the trigger event: runner created=false", "before the trigger event: store created=false",
                "before the trigger event: script support created=false",
                "before the trigger event: transaction manager created=false");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one");
        assertThat(context.getBeanFactory().containsSingleton("groovyBaseScriptSupport")).isTrue();
        assertThat(context.getBeanFactory().containsSingleton("groovyBaseStore")).isTrue();
    }

    /**
     * Where the changelog is kept is decided when the trigger event arrives, not while the application
     * context is built. With the default trigger event that is still the startup of the application.
     */
    @Test
    void storeThatCannotBeUsedFailsTheStartup() {
        eventScript("one.groovy", "one");

        assertThatThrownBy(() -> start("groovybase.store=mongodb")).rootCause()
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("groovybase.store=mongodb needs");
        assertThat(queryDatabase("SELECT MESSAGE FROM EVENTS")).isEmpty();
    }

    /** With a trigger event of the application, the application is running by the time the store is asked for. */
    @Test
    void storeThatCannotBeUsedIsReportedToWhoeverPublishesTheTriggerEventOfTheApplication() {
        eventScript("one.groovy", "one");
        ConfigurableApplicationContext context = start("groovybase.store=mongodb",
                "groovybase.trigger-event=cz.groovybase.testapp.DataLoadedEvent");

        assertThatThrownBy(() -> context.publishEvent(new DataLoadedEvent(this))).rootCause()
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("groovybase.store=mongodb needs");

        assertThat(context.getBean(ApplicationAvailability.class).getReadinessState())
                .isEqualTo(ReadinessState.REFUSING_TRAFFIC);
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.PENDING);
        assertThat(events(context)).isEmpty();
    }

    @Test
    void runnerOfTheApplicationIsTheOneTheTriggerStarts() {
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = start("test.custom-runner=true");

        assertThat(context.getBeanNamesForType(GroovyBaseRunner.class)).containsExactly("customRunner");
        assertThat(hooks().events()).containsExactly("run of the custom runner");
        assertThat(events(context)).containsExactly("one");
    }

    /** With lazy beans nothing but the trigger asks for the runner, and with it for the scripts. */
    @Test
    void invalidScriptStopsTheStartupAlsoWhenBeansAreCreatedLazily() {
        script("broken.groovy", "// groovybase: no-such-directive=1\n");

        assertThatThrownBy(() -> start("spring.main.lazy-initialization=true"))
                .hasRootCauseInstanceOf(ScriptValidationException.class);
        assertThat(queryDatabase("SELECT MESSAGE FROM EVENTS")).isEmpty();
    }
}
