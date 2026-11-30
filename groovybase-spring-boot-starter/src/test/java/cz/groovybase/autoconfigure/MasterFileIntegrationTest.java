package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ConfigurableApplicationContext;

import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.script.ScriptCatalog;
import cz.groovybase.script.ScriptOrder;
import cz.groovybase.script.ScriptValidationException;

/**
 * {@code groovybase.master-file}: the scripts and their order come from a master file instead of from
 * {@code groovybase.locations}.
 */
@Timeout(120)
class MasterFileIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    private void eventScriptIn(String path, String message) {
        write(path, "jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', '" + message + "')\n");
    }

    private void master(String path, String... includes) {
        StringBuilder xml = new StringBuilder("<groovybase>\n");
        for (String include : includes) {
            xml.append("    <include file=\"").append(include).append("\"/>\n");
        }
        write(path, xml.append("</groovybase>\n").toString());
    }

    private void write(String path, String content) {
        try {
            Path file = this.scriptDir.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private String masterFileProperty() {
        return "groovybase.master-file=" + this.scriptDir.toUri() + "master.xml";
    }

    @Test
    void scriptsRunInTheOrderOfTheMasterFile() {
        master("master.xml", "1.1/V10__ten.groovy", "1.0/master.xml", "R__refresh.groovy");
        master("1.0/master.xml", "V2__two.groovy", "../1.1/V1__one.groovy");
        eventScriptIn("1.1/V10__ten.groovy", "ten");
        eventScriptIn("1.1/V1__one.groovy", "one");
        eventScriptIn("1.0/V2__two.groovy", "two");
        eventScriptIn("R__refresh.groovy", "refresh");
        // In the directory groovybase.locations points to, but in no master file: neither run nor validated.
        script("helper.groovy", "throw new IllegalStateException('must not run')");
        eventScript("V99__not-listed.groovy", "not listed");

        ConfigurableApplicationContext context = start(masterFileProperty());

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(context)).isEmpty();
        assertThat(context.getBean(ScriptCatalog.class).order()).isEqualTo(ScriptOrder.AS_LISTED);
        assertThat(events(context)).containsExactly("ten", "two", "one", "refresh");
        assertThat(changelogIds(context)).containsExactly("R:refresh", "V:1", "V:10", "V:2");
    }

    @Test
    void masterFileOnTheClasspathIsFoundWithItsRelativePaths() {
        ConfigurableApplicationContext context = startApplication(false,
                "groovybase.master-file=classpath:/master-it/master.xml");

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("three", "refresh", "one");
        assertThat(changelogIds(context)).containsExactly("R:refresh", "V:1", "V:3");
    }

    @Test
    void switchingFromLocationsToAMasterFileRunsNothingAgain() {
        eventScript("V1__one.groovy", "one");
        eventScript("V2__two.groovy", "two");
        eventScript("R__refresh.groovy", "refresh");
        ConfigurableApplicationContext first = start();
        assertThat(events(first)).containsExactly("one", "two", "refresh");
        assertThat(first.getBean(ScriptCatalog.class).order()).isEqualTo(ScriptOrder.BY_VERSION);
        first.close();

        // The same scripts, now listed in another order, and one new script at the end.
        master("master.xml", "R__refresh.groovy", "V2__two.groovy", "V1__one.groovy", "next/V3__three.groovy");
        eventScriptIn("next/V3__three.groovy", "three");
        ConfigurableApplicationContext second = start(masterFileProperty());

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(second).executed()).isEqualTo(1);
        assertThat(events(second)).containsExactly("one", "two", "refresh", "three");
    }

    @Test
    void freelyNamedScriptsAreIdentifiedByTheirPath() {
        write("master.xml", """
                <groovybase>
                    <include file="1.0/init.groovy"/>
                    <include file="common/refresh.groovy" runOnChange="true"/>
                    <include file="1.1/init.groovy"/>
                    <include file="1.1/V7__seven.groovy"/>
                </groovybase>
                """);
        eventScriptIn("1.0/init.groovy", "init 1.0");
        eventScriptIn("common/refresh.groovy", "refresh");
        eventScriptIn("1.1/init.groovy", "init 1.1");
        eventScriptIn("1.1/V7__seven.groovy", "seven");

        ConfigurableApplicationContext first = start(masterFileProperty());

        assertThat(state(first).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(first)).containsExactly("init 1.0", "refresh", "init 1.1", "seven");
        assertThat(changelogIds(first)).containsExactly("P:1.0/init.groovy", "P:1.1/init.groovy",
                "P:common/refresh.groovy", "V:7");
        assertThat(changelogRow(first, "P:1.0/init.groovy")).containsEntry("script_type", "VERSIONED")
                .containsEntry("script_version", null).containsEntry("description", "init")
                .containsEntry("file_name", "1.0/init.groovy");
        assertThat(changelogRow(first, "P:common/refresh.groovy")).containsEntry("script_type", "REPEATABLE");
        first.close();

        // Nothing changed: nothing runs.
        ConfigurableApplicationContext second = start(masterFileProperty());
        assertThat(state(second).executed()).isZero();
        second.close();

        // A changed runOnChange script runs again; the others stay as they are.
        eventScriptIn("common/refresh.groovy", "refresh again");
        ConfigurableApplicationContext third = start(masterFileProperty());
        assertThat(state(third).executed()).isEqualTo(1);
        assertThat(events(third)).containsExactly("init 1.0", "refresh", "init 1.1", "seven", "refresh again");
        third.close();

        // A changed script that runs once is the same error as a changed versioned script.
        eventScriptIn("1.0/init.groovy", "init 1.0 changed");
        ConfigurableApplicationContext fourth = start(masterFileProperty());
        assertThat(exitCodes(fourth)).containsExactly(ExitCodes.VALIDATION_FAILED);
        assertThat(state(fourth).message()).contains("1.0/init.groovy");
        assertThat(events(fourth)).doesNotContain("init 1.0 changed");
    }

    @Test
    void movedFreelyNamedScriptIsANewScript() {
        master("master.xml", "1.0/init.groovy");
        eventScriptIn("1.0/init.groovy", "init");
        ConfigurableApplicationContext first = start(masterFileProperty());
        assertThat(changelogIds(first)).containsExactly("P:1.0/init.groovy");
        first.close();

        master("master.xml", "setup/init.groovy");
        eventScriptIn("setup/init.groovy", "init");
        ConfigurableApplicationContext second = start(masterFileProperty());

        assertThat(state(second).executed()).isEqualTo(1);
        assertThat(events(second)).containsExactly("init", "init");
        assertThat(changelogIds(second)).containsExactly("P:1.0/init.groovy", "P:setup/init.groovy");
    }

    @Test
    void freelyNamedScriptOutsideAMasterFileIsStillAnError() {
        script("init.groovy", "println 1");

        assertThatThrownBy(() -> start()).hasRootCauseInstanceOf(ScriptValidationException.class).rootCause()
                .hasMessageContaining("Invalid script name 'init.groovy'");
    }

    @Test
    void failedScriptStopsTheScriptsListedAfterIt() {
        master("master.xml", "V2__two.groovy", "V1__one.groovy", "V3__three.groovy");
        eventScriptIn("V2__two.groovy", "two");
        write("V1__one.groovy", "throw new IllegalStateException('one is broken')\n");
        eventScriptIn("V3__three.groovy", "three");

        ConfigurableApplicationContext first = start(masterFileProperty());

        assertThat(exitCodes(first)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(first)).containsExactly("two");
        assertThat(changelogIds(first)).containsExactly("V:1", "V:2");
        first.close();

        eventScriptIn("V1__one.groovy", "one");
        ConfigurableApplicationContext second = start(masterFileProperty());

        assertThat(exitCodes(second)).isEmpty();
        assertThat(events(second)).containsExactly("two", "one", "three");
    }

    @Test
    void missingMasterFileFailsTheStartup() {
        assertThatThrownBy(() -> start(masterFileProperty())).hasRootCauseInstanceOf(ScriptValidationException.class)
                .rootCause().hasMessageContaining("master.xml").hasMessageContaining("does not exist");
    }

    @Test
    void masterFileThatListsAMissingScriptFailsTheStartup() {
        master("master.xml", "V1__one.groovy");

        assertThatThrownBy(() -> start(masterFileProperty())).hasRootCauseInstanceOf(ScriptValidationException.class)
                .rootCause().hasMessageContaining("includes 'V1__one.groovy'").hasMessageContaining("does not exist");
    }

    @Test
    void masterFileCannotBeCombinedWithAnExternalDirectory() {
        master("master.xml");

        assertThatThrownBy(() -> start(masterFileProperty(), "groovybase.external-dir=" + this.scriptDir))
                .hasStackTraceContaining("groovybase.master-file and groovybase.external-dir cannot be combined");
    }
}
