package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.script.ScriptValidationException;

/**
 * Configuration properties: switching groovybase off, validation at startup, table names and the
 * external script directory.
 */
@Timeout(120)
class ConfigurationIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    private static boolean tableExists(ConfigurableApplicationContext context, String table) {
        return Boolean.TRUE.equals(jdbc(context).queryForObject(
                "SELECT COUNT(*) > 0 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?", Boolean.class, table));
    }

    @Test
    void defaultsUseJdbcTransactionsOfTheApplication() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start();

        assertThat(context.getBean(PlatformTransactionManager.class)).isInstanceOf(DataSourceTransactionManager.class);
        GroovyBaseProperties properties = context.getBean(GroovyBaseProperties.class);
        assertThat(properties.getMode()).isEqualTo(GroovyBaseMode.AUTO);
        assertThat(properties.getTable()).isEqualTo("GB_CHANGELOG");
        assertThat(properties.getLockTable()).isEqualTo("GB_LOCK");
        assertThat(properties.getExternalDir()).isEmpty();
        assertThat(properties.isBlockReadiness()).isTrue();
        assertThat(properties.getFailAction()).isEqualTo(FailAction.EXIT);
        assertThat(tableExists(context, "GB_CHANGELOG")).isTrue();
        assertThat(tableExists(context, "GB_LOCK")).isTrue();
    }

    @Test
    void applicationWithoutTransactionManagerGetsPlainJdbcTransactions() {
        eventScript("V1__one.groovy", "one");
        script("V2__two.groovy", """
                import org.springframework.transaction.support.TransactionSynchronizationManager
                jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)',
                        'tx=' + TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException('must be rolled back')
                """);

        ConfigurableApplicationContext context = start("spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration");

        assertThat(context.getBeanNamesForType(PlatformTransactionManager.class)).isEmpty();
        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(events(context)).containsExactly("one");
        assertThat(changelogIds(context)).containsExactly("V:1", "V:2");
    }

    @Test
    void exitHandlerThatThrowsFailsTheStartupInsteadOfEndingTheJvm() {
        script("V1__one.groovy", "throw new IllegalStateException('import failed')");

        assertThatThrownBy(() -> start("test.exit=throw")).isInstanceOf(IllegalStateException.class)
                .hasMessage("groovybase failed with exit code 1");
    }

    @Test
    void enabledFalseSwitchesEverythingOff() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start("groovybase.enabled=false");

        assertThat(context.getBeanNamesForType(GroovyBaseRunner.class)).isEmpty();
        assertThat(context.getBeanNamesForType(GroovyBaseTrigger.class)).isEmpty();
        assertThat(events(context)).isEmpty();
        assertThat(tableExists(context, "GB_CHANGELOG")).isFalse();
    }

    @Test
    void modeOffSwitchesEverythingOff() {
        eventScript("V1__one.groovy", "one");
        // an invalid script would fail the startup if groovybase were active
        script("not-a-script.groovy", "println 1");

        ConfigurableApplicationContext context = start("groovybase.mode=off");

        assertThat(context.getBeanNamesForType(GroovyBaseRunner.class)).isEmpty();
        assertThat(events(context)).isEmpty();
        assertThat(tableExists(context, "GB_LOCK")).isFalse();
    }

    @Test
    void noScriptsAtAllIsFine() {
        ConfigurableApplicationContext context = start();

        assertThat(state(context).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(exitCodes(context)).isEmpty();
        assertThat(tableExists(context, "GB_CHANGELOG")).isFalse();
    }

    @Test
    void customTableNamesAreUsed() {
        eventScript("V1__one.groovy", "one");

        ConfigurableApplicationContext context = start("groovybase.table=APP_SCRIPT_LOG",
                "groovybase.lock-table=APP_SCRIPT_LOCK");

        assertThat(jdbc(context).queryForList("SELECT SCRIPT_ID FROM APP_SCRIPT_LOG", String.class))
                .containsExactly("V:1");
        assertThat(jdbc(context).queryForObject("SELECT COUNT(*) FROM APP_SCRIPT_LOCK", Integer.class)).isEqualTo(1);
        assertThat(tableExists(context, "GB_CHANGELOG")).isFalse();
        assertThat(tableExists(context, "GB_LOCK")).isFalse();
    }

    @Test
    void duplicateVersionFailsTheStartup() {
        eventScript("V1__one.groovy", "one");
        eventScript("V001__uno.groovy", "uno");

        assertThatThrownBy(() -> start()).hasRootCauseInstanceOf(ScriptValidationException.class)
                .rootCause().hasMessageContaining("Duplicate script version 1").hasMessageContaining("V1__one.groovy")
                .hasMessageContaining("V001__uno.groovy");
    }

    @Test
    void scriptWithInvalidNameFailsTheStartup() {
        eventScript("V1_one.groovy", "one");

        assertThatThrownBy(() -> start()).hasRootCauseInstanceOf(ScriptValidationException.class).rootCause()
                .hasMessageContaining("V1_one.groovy");
    }

    @Test
    void scriptWithUnknownDirectiveFailsTheStartup() {
        script("V1__one.groovy", "// groovybase: transactinal=false\nprintln 1\n");

        assertThatThrownBy(() -> start()).hasRootCauseInstanceOf(ScriptValidationException.class).rootCause()
                .hasMessageContaining("transactinal");
    }

    @Test
    void invalidPropertiesFailTheStartup() {
        assertThatThrownBy(() -> start("groovybase.dependencies[0].type=http"))
                .hasStackTraceContaining("requires an absolute http(s) 'url'");
        assertThatThrownBy(() -> start("groovybase.dependencies[0].type=tcp", "groovybase.dependencies[0].host=db"))
                .hasStackTraceContaining("type 'tcp' requires 'host' and 'port'");
        assertThatThrownBy(() -> start("groovybase.dependencies[0].type=http",
                "groovybase.dependencies[0].url=http://localhost/health",
                "groovybase.dependencies[0].retry.multiplier=0.5")).hasStackTraceContaining("multiplier");
        assertThatThrownBy(() -> start("groovybase.table=GB CHANGELOG; DROP TABLE EVENTS"))
                .hasStackTraceContaining("must be a plain SQL identifier");
        assertThatThrownBy(() -> start("groovybase.lock-ttl=1s"))
                .hasStackTraceContaining("lock-ttl must be at least 3 seconds");
        assertThatThrownBy(() -> start("groovybase.mode=sometimes")).hasStackTraceContaining("groovybase.mode");
        assertThatThrownBy(() -> start("groovybase.dependencies-on-timeout=ignore"))
                .hasStackTraceContaining("dependencies-on-timeout");
    }

    @Test
    void unknownTriggerEventClassFailsTheStartup() {
        assertThatThrownBy(() -> start("groovybase.trigger-event=com.example.NoSuchEvent"))
                .hasStackTraceContaining("groovybase.trigger-event").hasStackTraceContaining("com.example.NoSuchEvent");
    }

    @Test
    void externalDirectoryIsNotReadUnlessConfigured(@TempDir Path externalDir) throws IOException {
        eventScript("V1__one.groovy", "one");
        Files.writeString(externalDir.resolve("V2__external.groovy"),
                "jdbc.update(\"INSERT INTO EVENTS (MESSAGE) VALUES ('from the external directory')\")\n");

        ConfigurableApplicationContext withoutExternalDir = start();

        assertThat(events(withoutExternalDir)).containsExactly("one");
        withoutExternalDir.close();

        ConfigurableApplicationContext withExternalDir = start("groovybase.external-dir=" + externalDir);

        assertThat(events(withExternalDir)).containsExactly("one", "from the external directory");
        assertThat(changelogIds(withExternalDir)).containsExactly("V:1", "V:2");
    }

    @Test
    void externalScriptWithTheVersionOfABundledScriptFailsTheStartup(@TempDir Path externalDir)
            throws IOException {
        eventScript("V1__one.groovy", "one");
        Files.writeString(externalDir.resolve("V1__override.groovy"), "println 'not allowed to replace V1'\n");

        assertThatThrownBy(() -> start("groovybase.external-dir=" + externalDir))
                .hasRootCauseInstanceOf(ScriptValidationException.class);
    }

    @Test
    void missingExternalDirectoryFailsTheStartup(@TempDir Path parent) {
        assertThatThrownBy(() -> start("groovybase.external-dir=" + parent.resolve("not-mounted")))
                .hasStackTraceContaining("groovybase.external-dir").hasStackTraceContaining("is not a directory");
    }

    @Test
    void configurationMetadataDescribesTheProperties() throws IOException {
        String metadata;
        try (InputStream in = getClass().getResourceAsStream("/META-INF/spring-configuration-metadata.json")) {
            assertThat(in).as("spring-configuration-metadata.json generated by the annotation processor").isNotNull();
            metadata = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String property : new String[] { "enabled", "mode", "locations", "table", "lock-table", "lock-timeout",
                "lock-ttl", "checksum-mismatch", "block-readiness", "fail-action", "external-dir", "transactional",
                "trigger-event", "dependencies", "dependencies-timeout", "dependencies-on-timeout" }) {
            assertThat(metadata).contains("\"name\": \"groovybase." + property + "\"");
        }
        assertThat(metadata).contains("\"description\": \"Whether groovybase is enabled.\"").contains("run-once")
                .contains("stay-unready").contains("\"value\": \"exception\"").contains("\"value\": \"error\"");
    }
}
