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
import cz.groovybase.script.ScriptValidationException;

/**
 * {@code groovybase.master-file}: master files a test writes by hand, with directories, nested master
 * files and a changing order. The other integration tests leave the master file to their base class.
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

    /** Starts the application with the master file the test wrote into its directory. */
    private ConfigurableApplicationContext startWithMasterFile() {
        return startApplication(false, "groovybase.master-file=" + masterFile());
    }

    @Test
    void scriptsRunInTheOrderOfTheMasterFile() {
        master("master.xml", "1.1/ten.groovy", "1.0/master.xml", "refresh.groovy");
        master("1.0/master.xml", "two.groovy", "../1.1/one.groovy");
        eventScriptIn("1.1/ten.groovy", "ten");
        eventScriptIn("1.1/one.groovy", "one");
        eventScriptIn("1.0/two.groovy", "two");
        eventScriptIn("refresh.groovy", "refresh");
        // Next to the master file, but listed in none: neither run nor validated.
        write("helper.groovy", "throw new IllegalStateException('must not run')");
        write("not-a-script", "// groovybase: no-such-directive=1\n");

        ConfigurableApplicationContext context = startWithMasterFile();

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(context)).isEmpty();
        assertThat(events(context)).containsExactly("ten", "two", "one", "refresh");
        assertThat(changelogIds(context)).containsExactly("P:1.0/two.groovy", "P:1.1/one.groovy", "P:1.1/ten.groovy",
                "P:refresh.groovy");
    }

    @Test
    void masterFileOnTheClasspathIsFoundWithItsRelativePaths() {
        ConfigurableApplicationContext context = startApplication(false,
                "groovybase.master-file=classpath:/master-it/master.xml");

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(context)).containsExactly("three", "refresh", "one");
        assertThat(changelogIds(context)).containsExactly("P:1.0/one.groovy", "P:1.0/refresh.groovy",
                "P:1.1/three.groovy");
        assertThat(changelogRow(context, "P:1.0/refresh.groovy")).containsEntry("script_type", "REPEATABLE");
    }

    @Test
    void listingTheSameScriptsInAnotherOrderRunsNothingAgain() {
        master("master.xml", "one.groovy", "two.groovy", "refresh.groovy");
        eventScriptIn("one.groovy", "one");
        eventScriptIn("two.groovy", "two");
        eventScriptIn("refresh.groovy", "refresh");
        ConfigurableApplicationContext first = startWithMasterFile();
        assertThat(events(first)).containsExactly("one", "two", "refresh");
        first.close();

        // The same scripts, now listed in another order, and one new script at the end.
        master("master.xml", "refresh.groovy", "two.groovy", "one.groovy", "next/three.groovy");
        eventScriptIn("next/three.groovy", "three");
        ConfigurableApplicationContext second = startWithMasterFile();

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(state(second).executed()).isEqualTo(1);
        assertThat(events(second)).containsExactly("one", "two", "refresh", "three");
    }

    @Test
    void scriptsAreIdentifiedByTheirPath() {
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

        ConfigurableApplicationContext first = startWithMasterFile();

        assertThat(state(first).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(events(first)).containsExactly("init 1.0", "refresh", "init 1.1", "seven");
        assertThat(changelogIds(first)).containsExactly("P:1.0/init.groovy", "P:1.1/V7__seven.groovy",
                "P:1.1/init.groovy", "P:common/refresh.groovy");
        assertThat(changelogRow(first, "P:1.0/init.groovy")).containsEntry("script_type", "VERSIONED")
                .containsEntry("description", "init").containsEntry("file_name", "1.0/init.groovy")
                .doesNotContainKey("script_version");
        assertThat(changelogRow(first, "P:common/refresh.groovy")).containsEntry("script_type", "REPEATABLE");
        first.close();

        // Nothing changed: nothing runs.
        ConfigurableApplicationContext second = startWithMasterFile();
        assertThat(state(second).executed()).isZero();
        second.close();

        // A changed runOnChange script runs again; the others stay as they are.
        eventScriptIn("common/refresh.groovy", "refresh again");
        ConfigurableApplicationContext third = startWithMasterFile();
        assertThat(state(third).executed()).isEqualTo(1);
        assertThat(events(third)).containsExactly("init 1.0", "refresh", "init 1.1", "seven", "refresh again");
        third.close();

        // A changed script that runs once is an error.
        eventScriptIn("1.0/init.groovy", "init 1.0 changed");
        ConfigurableApplicationContext fourth = startWithMasterFile();
        assertThat(exitCodes(fourth)).containsExactly(ExitCodes.VALIDATION_FAILED);
        assertThat(state(fourth).message()).contains("1.0/init.groovy");
        assertThat(events(fourth)).doesNotContain("init 1.0 changed");
    }

    @Test
    void movedScriptIsANewScript() {
        master("master.xml", "1.0/init.groovy");
        eventScriptIn("1.0/init.groovy", "init");
        ConfigurableApplicationContext first = startWithMasterFile();
        assertThat(changelogIds(first)).containsExactly("P:1.0/init.groovy");
        first.close();

        master("master.xml", "setup/init.groovy");
        eventScriptIn("setup/init.groovy", "init");
        ConfigurableApplicationContext second = startWithMasterFile();

        assertThat(state(second).executed()).isEqualTo(1);
        assertThat(events(second)).containsExactly("init", "init");
        assertThat(changelogIds(second)).containsExactly("P:1.0/init.groovy", "P:setup/init.groovy");
    }

    @Test
    void failedScriptStopsTheScriptsListedAfterIt() {
        master("master.xml", "two.groovy", "one.groovy", "three.groovy");
        eventScriptIn("two.groovy", "two");
        write("one.groovy", "throw new IllegalStateException('one is broken')\n");
        eventScriptIn("three.groovy", "three");

        ConfigurableApplicationContext first = startWithMasterFile();

        assertThat(exitCodes(first)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(first)).containsExactly("two");
        assertThat(changelogIds(first)).containsExactly("P:one.groovy", "P:two.groovy");
        first.close();

        eventScriptIn("one.groovy", "one");
        ConfigurableApplicationContext second = startWithMasterFile();

        assertThat(exitCodes(second)).isEmpty();
        assertThat(events(second)).containsExactly("two", "one", "three");
    }

    @Test
    void missingMasterFileFailsTheStartup() {
        assertThatThrownBy(this::startWithMasterFile).hasRootCauseInstanceOf(ScriptValidationException.class)
                .rootCause().hasMessageContaining("master.xml").hasMessageContaining("does not exist");
    }

    @Test
    void masterFileThatListsAMissingScriptFailsTheStartup() {
        master("master.xml", "one.groovy");

        assertThatThrownBy(this::startWithMasterFile).hasRootCauseInstanceOf(ScriptValidationException.class)
                .rootCause().hasMessageContaining("includes 'one.groovy'").hasMessageContaining("does not exist");
    }

    @Test
    void scriptOutsideTheDirectoryOfTheMasterFileIsListedWithItsLocation() throws IOException {
        Path elsewhere = Files.createTempDirectory(this.scriptDir.getParent(), "elsewhere");
        Files.writeString(elsewhere.resolve("external.groovy"),
                "jdbc.update(\"INSERT INTO EVENTS (MESSAGE) VALUES ('from another directory')\")\n");
        eventScriptIn("one.groovy", "one");
        master("master.xml", "one.groovy");
        ConfigurableApplicationContext first = startWithMasterFile();
        assertThat(events(first)).containsExactly("one");
        first.close();

        master("master.xml", "one.groovy", elsewhere.resolve("external.groovy").toUri().toString());
        ConfigurableApplicationContext second = startWithMasterFile();

        assertThat(events(second)).containsExactly("one", "from another directory");
        assertThat(changelogIds(second)).hasSize(2).first().asString().startsWith("P:file:")
                .endsWith("/external.groovy");
    }
}
