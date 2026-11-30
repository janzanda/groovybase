package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class MigrationScriptTest {

    @Test
    void scriptNamedByTheConventionIsIdentifiedByItsVersionOrDescription() {
        MigrationScript versioned = MigrationScript.of("V001__init-roles.groovy", "test:a", "println 1");
        MigrationScript repeatable = MigrationScript.of("R__refresh.groovy", "test:b", "println 2");

        assertThat(versioned.id()).isEqualTo("V:1");
        assertThat(versioned.hasPathIdentity()).isFalse();
        assertThat(repeatable.id()).isEqualTo("R:refresh");
        assertThat(repeatable.hasPathIdentity()).isFalse();
    }

    @Test
    void scriptIdentifiedByItsPathKeepsThePathAsItsName() {
        MigrationScript script = MigrationScript.ofPath("1.0/init-roles.v2.GROOVY", "test:a",
                "println 1".getBytes(StandardCharsets.UTF_8), false);

        assertThat(script.id()).isEqualTo("P:1.0/init-roles.v2.GROOVY");
        assertThat(script.hasPathIdentity()).isTrue();
        assertThat(script.type()).isEqualTo(ScriptType.VERSIONED);
        assertThat(script.version()).isNull();
        assertThat(script.fileName()).isEqualTo("1.0/init-roles.v2.GROOVY");
        assertThat(script.description()).isEqualTo("init-roles.v2");
        assertThat(script.extension()).isEqualTo("groovy");
        assertThat(script.location()).isEqualTo("test:a");
        assertThat(script.checksum()).isEqualTo(Checksums.sha256("println 1"));
        assertThat(script).hasToString("1.0/init-roles.v2.GROOVY");
    }

    @Test
    void scriptIdentifiedByItsPathCanBeRepeatable() {
        MigrationScript script = MigrationScript.ofPath("refresh.groovy", "test:a", "println 1", true);

        assertThat(script.id()).isEqualTo("P:refresh.groovy");
        assertThat(script.type()).isEqualTo(ScriptType.REPEATABLE);
        assertThat(script.description()).isEqualTo("refresh");
    }

    @Test
    void sameFileNameInTwoDirectoriesIsTwoScripts() {
        assertThat(MigrationScript.ofPath("1.0/init.groovy", "test:a", "1", false).id())
                .isNotEqualTo(MigrationScript.ofPath("1.1/init.groovy", "test:b", "1", false).id());
    }

    @Test
    void scriptIdentifiedByItsPathReadsTheDirectivesOfItsHeader() {
        MigrationScript script = MigrationScript.ofPath("1.0/big-import.groovy", "test:a",
                "// groovybase: transactional=false\nprintln 1\n", false);

        assertThat(script.transactional()).isFalse();
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.ofPath("1.0/big-import.groovy", "test:a",
                        "// groovybase: transactinal=false\n", false))
                .withMessageContaining("1.0/big-import.groovy").withMessageContaining("transactinal");
    }

    @Test
    void pathWithoutAnExtensionIsRejected() {
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.ofPath("1.0/init-roles", "test:a", "1", false))
                .withMessageContaining("'1.0/init-roles' has no file extension");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.ofPath("release.1/init-roles", "test:a", "1", false))
                .withMessageContaining("has no file extension");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.ofPath("1.0/.groovy", "test:a", "1", false))
                .withMessageContaining("has no file extension");
    }

    @Test
    void pathLongerThanTheChangelogColumnIsRejected() {
        String longest = "d/".repeat(91) + "x.groovy";
        assertThat(longest).hasSize(MigrationScript.MAX_PATH_LENGTH);

        assertThat(MigrationScript.ofPath(longest, "test:a", "1", false).id()).hasSize(192);
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.ofPath("d" + longest, "test:a", "1", false))
                .withMessageContaining("is longer than 190 characters");
    }
}
