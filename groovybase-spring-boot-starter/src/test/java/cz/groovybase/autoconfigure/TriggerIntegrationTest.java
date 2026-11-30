package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.script.ScriptValidationException;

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
                "script support created=false", "transaction manager created=false", "data source created=false");
        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("one");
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
