package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

class MigrationScriptTest {

    @Test
    void nameOfTheFileSaysNothingAboutTheScript() {
        MigrationScript first = MigrationScript.of("V001__init-roles.groovy", "test:a", "println 1", false);
        MigrationScript second = MigrationScript.of("V1__init-roles.groovy", "test:b", "println 1", false);
        MigrationScript third = MigrationScript.of("R__refresh.groovy", "test:c", "println 2", false);

        assertThat(first.id()).isEqualTo("P:V001__init-roles.groovy");
        assertThat(first.description()).isEqualTo("V001__init-roles");
        assertThat(second.id()).isEqualTo("P:V1__init-roles.groovy");
        assertThat(third.id()).isEqualTo("P:R__refresh.groovy");
        assertThat(third.type()).isEqualTo(ScriptType.VERSIONED);
    }

    @Test
    void scriptKeepsItsPathAsItsName() {
        MigrationScript script = MigrationScript.of("1.0/init-roles.v2.GROOVY", "test:a",
                "println 1".getBytes(StandardCharsets.UTF_8), false);

        assertThat(script.id()).isEqualTo("P:1.0/init-roles.v2.GROOVY");
        assertThat(script.type()).isEqualTo(ScriptType.VERSIONED);
        assertThat(script.fileName()).isEqualTo("1.0/init-roles.v2.GROOVY");
        assertThat(script.description()).isEqualTo("init-roles.v2");
        assertThat(script.extension()).isEqualTo("groovy");
        assertThat(script.location()).isEqualTo("test:a");
        assertThat(script.checksum()).isEqualTo(Checksums.sha256("println 1"));
        assertThat(script).hasToString("1.0/init-roles.v2.GROOVY");
    }

    @Test
    void scriptCanBeRepeatable() {
        MigrationScript script = MigrationScript.of("refresh.groovy", "test:a", "println 1", true);

        assertThat(script.id()).isEqualTo("P:refresh.groovy");
        assertThat(script.type()).isEqualTo(ScriptType.REPEATABLE);
        assertThat(script.description()).isEqualTo("refresh");
    }

    @Test
    void sameFileNameInTwoDirectoriesIsTwoScripts() {
        assertThat(MigrationScript.of("1.0/init.groovy", "test:a", "1", false).id())
                .isNotEqualTo(MigrationScript.of("1.1/init.groovy", "test:b", "1", false).id());
    }

    @Test
    void scriptReadsTheDirectivesOfItsHeader() {
        MigrationScript script = MigrationScript.of("1.0/big-import.groovy", "test:a",
                "// groovybase: transactional=false\nprintln 1\n", false);

        assertThat(script.transactional()).isFalse();
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.of("1.0/big-import.groovy", "test:a",
                        "// groovybase: transactinal=false\n", false))
                .withMessageContaining("1.0/big-import.groovy").withMessageContaining("transactinal");
    }

    @Test
    void scriptAcceptsNoChecksumButItsOwnUnlessItIsGivenSome() {
        MigrationScript script = MigrationScript.of("1.0/init-roles.groovy", "test:a", "println 2", false);
        String earlier = Checksums.sha256("println 1");
        String earliest = Checksums.sha256("println 0");

        MigrationScript repaired = script.withValidChecksums(List.of(" " + earlier.toUpperCase() + " ", earliest));

        assertThat(script.validChecksums()).isEmpty();
        assertThat(repaired.validChecksums()).containsExactlyInAnyOrder(earlier, earliest);
        assertThat(repaired.checksum()).isEqualTo(script.checksum());
        assertThat(repaired.id()).isEqualTo(script.id());
        assertThat(repaired.content()).isEqualTo(script.content());
        // the script as it was created before there were valid checksums
        assertThat(new MigrationScript(script.id(), script.type(), script.description(), script.fileName(),
                script.extension(), script.location(), script.content(), script.checksum(), script.transactional()))
                .isEqualTo(script);
    }

    @Test
    void validChecksumMustBeAChecksum() {
        MigrationScript script = MigrationScript.of("1.0/init-roles.groovy", "test:a", "println 2", false);

        for (String notAChecksum : List.of("4e11...b980", "", Checksums.sha256("println 1").substring(1),
                Checksums.sha256("println 1") + "0", "g".repeat(64))) {
            assertThatExceptionOfType(ScriptValidationException.class)
                    .isThrownBy(() -> script.withValidChecksums(List.of(notAChecksum)))
                    .withMessageContaining("1.0/init-roles.groovy")
                    .withMessageContaining("validChecksum '" + notAChecksum + "' is not a checksum");
        }
    }

    @Test
    void repeatableScriptCannotHaveAValidChecksum() {
        MigrationScript repeatable = MigrationScript.of("refresh.groovy", "test:a", "println 2", true);

        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> repeatable.withValidChecksums(List.of(Checksums.sha256("println 1"))))
                .withMessageContaining("refresh.groovy").withMessageContaining("runOnChange")
                .withMessageContaining("cannot have a validChecksum");
    }

    @Test
    void pathWithoutAnExtensionIsRejected() {
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.of("1.0/init-roles", "test:a", "1", false))
                .withMessageContaining("'1.0/init-roles' has no file extension");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.of("release.1/init-roles", "test:a", "1", false))
                .withMessageContaining("has no file extension");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.of("1.0/.groovy", "test:a", "1", false))
                .withMessageContaining("has no file extension");
    }

    @Test
    void pathLongerThanTheChangelogColumnIsRejected() {
        String longest = "d/".repeat(91) + "x.groovy";
        assertThat(longest).hasSize(MigrationScript.MAX_PATH_LENGTH);

        assertThat(MigrationScript.of(longest, "test:a", "1", false).id()).hasSize(192);
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> MigrationScript.of("d" + longest, "test:a", "1", false))
                .withMessageContaining("is longer than 190 characters");
    }
}
