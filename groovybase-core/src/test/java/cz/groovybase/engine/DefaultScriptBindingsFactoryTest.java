package cz.groovybase.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

import cz.groovybase.script.MigrationScript;

class DefaultScriptBindingsFactoryTest {

    private static String loggerName(String path) {
        return DefaultScriptBindingsFactory.loggerName(MigrationScript.of(path, "test:" + path, "println 1", false));
    }

    @Test
    void loggerOfAScriptIsNamedAfterItsPathWithoutTheExtension() {
        assertThat(loggerName("init-roles.groovy")).isEqualTo("groovybase.script.init-roles");
    }

    @Test
    void directoriesOfThePathAreLevelsOfTheLoggerName() {
        assertThat(loggerName("v3_8/sample-organizations.groovy"))
                .isEqualTo("groovybase.script.v3_8.sample-organizations");
        assertThat(loggerName("tenants/acme/import.groovy")).isEqualTo("groovybase.script.tenants.acme.import");
    }

    @Test
    void dotInsideANameIsNotALevel() {
        assertThat(loggerName("1.0/init-roles.groovy")).isEqualTo("groovybase.script.1_0.init-roles");
        assertThat(loggerName("release-1.2.3/data.fix.groovy")).isEqualTo("groovybase.script.release-1_2_3.data_fix");
    }

    @Test
    void prefixOfAPathIsALevelWithoutItsColonAndSlashes() {
        assertThat(loggerName("classpath:/shared/audit.groovy")).isEqualTo("groovybase.script.classpath.shared.audit");
        assertThat(loggerName("file:/etc/app/scripts/fix.groovy"))
                .isEqualTo("groovybase.script.file.etc.app.scripts.fix");
        assertThat(loggerName("file:///etc/app/fix.groovy")).isEqualTo("groovybase.script.file.etc.app.fix");
    }

    @Test
    void logLevelOfADirectoryAppliesToItsScripts() {
        Logger directory = (Logger) LoggerFactory.getLogger("groovybase.script.1_0");
        Logger script = (Logger) LoggerFactory.getLogger(loggerName("1.0/init-roles.groovy"));
        Logger elsewhere = (Logger) LoggerFactory.getLogger(loggerName("1.1/init-roles.groovy"));
        Level before = directory.getLevel();
        try {
            directory.setLevel(Level.TRACE);

            assertThat(script.isTraceEnabled()).isTrue();
            assertThat(elsewhere.isTraceEnabled()).isFalse();
        }
        finally {
            directory.setLevel(before);
        }
    }
}
