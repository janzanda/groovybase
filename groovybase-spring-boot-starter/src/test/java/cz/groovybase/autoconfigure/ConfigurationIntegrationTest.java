package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.script.ScriptLocator;
import cz.groovybase.script.ScriptValidationException;

/**
 * Configuration properties: switching groovybase off, validation at startup, table names and the
 * master file.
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
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = start();

        assertThat(context.getBean(PlatformTransactionManager.class)).isInstanceOf(DataSourceTransactionManager.class);
        GroovyBaseProperties properties = context.getBean(GroovyBaseProperties.class);
        assertThat(properties.getMode()).isEqualTo(GroovyBaseMode.AUTO);
        assertThat(properties.getTable()).isEqualTo("GB_CHANGELOG");
        assertThat(properties.getLockTable()).isEqualTo("GB_LOCK");
        assertThat(properties.getMasterFile()).isEqualTo(masterFile());
        assertThat(properties.isBlockReadiness()).isTrue();
        assertThat(properties.getFailAction()).isEqualTo(FailAction.EXIT);
        assertThat(tableExists(context, "GB_CHANGELOG")).isTrue();
        assertThat(tableExists(context, "GB_LOCK")).isTrue();
    }

    @Test
    void applicationWithoutTransactionManagerGetsPlainJdbcTransactions() {
        eventScript("one.groovy", "one");
        script("two.groovy", """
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
        assertThat(changelogIds(context)).containsExactly("P:one.groovy", "P:two.groovy");
    }

    @Test
    void scriptOfAnApplicationSeesTheLockOfTheRun() {
        script("one.groovy", """
                lock.ensureHeld()
                jdbc.update('INSERT INTO EVENTS (MESSAGE) VALUES (?)', 'held=' + lock.isValid())
                """);

        ConfigurableApplicationContext context = start();

        assertThat(events(context)).containsExactly("held=true");
    }

    @Test
    void exitHandlerThatThrowsFailsTheStartupInsteadOfEndingTheJvm() {
        script("one.groovy", "throw new IllegalStateException('import failed')");

        assertThatThrownBy(() -> start("test.exit=throw")).isInstanceOf(IllegalStateException.class)
                .hasMessage("groovybase failed with exit code 1");
    }

    @Test
    void enabledFalseSwitchesEverythingOff() {
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = start("groovybase.enabled=false");

        assertThat(context.getBeanNamesForType(GroovyBaseRunner.class)).isEmpty();
        assertThat(context.getBeanNamesForType(GroovyBaseTrigger.class)).isEmpty();
        assertThat(events(context)).isEmpty();
        assertThat(tableExists(context, "GB_CHANGELOG")).isFalse();
    }

    @Test
    void modeOffSwitchesEverythingOff() {
        eventScript("one.groovy", "one");
        // an invalid script would fail the startup if groovybase were active
        script("broken.groovy", "// groovybase: no-such-directive=1\n");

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
        eventScript("one.groovy", "one");

        ConfigurableApplicationContext context = start("groovybase.table=APP_SCRIPT_LOG",
                "groovybase.lock-table=APP_SCRIPT_LOCK");

        assertThat(jdbc(context).queryForList("SELECT SCRIPT_ID FROM APP_SCRIPT_LOG", String.class))
                .containsExactly("P:one.groovy");
        assertThat(jdbc(context).queryForObject("SELECT COUNT(*) FROM APP_SCRIPT_LOCK", Integer.class)).isEqualTo(1);
        assertThat(tableExists(context, "GB_CHANGELOG")).isFalse();
        assertThat(tableExists(context, "GB_LOCK")).isFalse();
    }

    @Test
    void applicationWithoutAMasterFileAtTheDefaultLocationHasNoScripts() {
        GenericApplicationContext withoutMasterFile = new GenericApplicationContext();
        withoutMasterFile.setClassLoader(new FilteredClassLoader(new ClassPathResource("groovybase/master.xml")));
        GroovyBaseProperties defaults = new GroovyBaseProperties();
        assertThat(defaults.getMasterFile()).isEqualTo("classpath:/groovybase/master.xml");

        ScriptLocator locator = new GroovyBaseAutoConfiguration().groovyBaseScriptLocator(defaults, withoutMasterFile);

        assertThat(locator.locate()).isEmpty();
    }

    @Test
    void masterFileThatWasConfiguredMustExist() {
        assertThatThrownBy(() -> startApplication(false, "groovybase.master-file=classpath:/no-such/master.xml"))
                .hasRootCauseInstanceOf(ScriptValidationException.class).rootCause()
                .hasMessageContaining("classpath:/no-such/master.xml").hasMessageContaining("does not exist");
    }

    @Test
    void nameOfAScriptHasNoMeaning() {
        eventScript("V2__two.groovy", "two");
        eventScript("V1__one.groovy", "one");
        eventScript("R__again.groovy", "again");
        start().close();
        eventScript("V0__zero.groovy", "zero");

        ConfigurableApplicationContext second = start();

        assertThat(events(second)).containsExactly("two", "one", "again", "zero");
        assertThat(changelogIds(second)).containsExactly("P:R__again.groovy", "P:V0__zero.groovy",
                "P:V1__one.groovy", "P:V2__two.groovy");
        assertThat(changelogRow(second, "P:R__again.groovy")).containsEntry("script_type", "VERSIONED");
    }

    @Test
    void scriptWithoutAFileExtensionFailsTheStartup() {
        eventScript("one", "one");

        assertThatThrownBy(() -> start()).hasRootCauseInstanceOf(ScriptValidationException.class).rootCause()
                .hasMessageContaining("'one' has no file extension");
    }

    /**
     * The trigger event of this start never arrives, so nobody asks for the runner: the script is refused
     * while the application context is built.
     */
    @Test
    void scriptInALanguageNoExecutorRunsFailsTheStartup() {
        script("one.kts", "println(1)\n");

        assertThatThrownBy(() -> start("groovybase.trigger-event=cz.groovybase.testapp.DataLoadedEvent"))
                .hasRootCauseInstanceOf(ScriptValidationException.class).rootCause().hasMessageContaining(".kts");
    }

    @Test
    void scriptWithUnknownDirectiveFailsTheStartup() {
        script("one.groovy", "// groovybase: transactinal=false\nprintln 1\n");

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
    void configurationMetadataDescribesTheProperties() throws IOException {
        String metadata;
        try (InputStream in = getClass().getResourceAsStream("/META-INF/spring-configuration-metadata.json")) {
            assertThat(in).as("spring-configuration-metadata.json generated by the annotation processor").isNotNull();
            metadata = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String property : new String[] { "enabled", "mode", "master-file", "table", "lock-table", "lock-timeout",
                "lock-ttl", "checksum-mismatch", "orphaned-entries", "block-readiness", "fail-action", "transactional",
                "trigger-event", "dependencies", "dependencies-timeout", "dependencies-on-timeout" }) {
            assertThat(metadata).contains("\"name\": \"groovybase." + property + "\"");
        }
        assertThat(metadata).doesNotContain("groovybase.locations").doesNotContain("groovybase.external-dir");
        assertThat(metadata).contains("\"description\": \"Whether groovybase is enabled.\"").contains("run-once")
                .contains("stay-unready").contains("\"value\": \"exception\"").contains("\"value\": \"error\"");
    }
}
