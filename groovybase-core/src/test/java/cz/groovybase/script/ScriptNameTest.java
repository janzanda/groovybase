package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ScriptNameTest {

    @Test
    void parsesVersionedName() {
        ScriptName name = ScriptName.parse("V001__init-roles.groovy");

        assertThat(name.type()).isEqualTo(ScriptType.VERSIONED);
        assertThat(name.version().raw()).isEqualTo("001");
        assertThat(name.description()).isEqualTo("init-roles");
        assertThat(name.extension()).isEqualTo("groovy");
    }

    @Test
    void parsesDottedAndUnderscoredVersions() {
        assertThat(ScriptName.parse("V1.2__a.groovy").version().canonical()).isEqualTo("1.2");
        assertThat(ScriptName.parse("V1_2__a.groovy").version().canonical()).isEqualTo("1.2");
        assertThat(ScriptName.parse("V1_2__a.groovy").description()).isEqualTo("a");
    }

    @Test
    void descriptionMayContainDotsAndUnderscores() {
        ScriptName name = ScriptName.parse("V2__load__data.v2.GROOVY");

        assertThat(name.description()).isEqualTo("load__data.v2");
        assertThat(name.extension()).isEqualTo("groovy");
    }

    @Test
    void tellsANameOfTheConventionFromAFreeName() {
        assertThat(ScriptName.followsConvention("V001__init-roles.groovy")).isTrue();
        assertThat(ScriptName.followsConvention("V1.2__a.kts")).isTrue();
        assertThat(ScriptName.followsConvention("R__refresh-cache.groovy")).isTrue();

        assertThat(ScriptName.followsConvention("init-roles.groovy")).isFalse();
        assertThat(ScriptName.followsConvention("V1_init.groovy")).isFalse();
        assertThat(ScriptName.followsConvention("v001__init-roles.groovy")).isFalse();
        assertThat(ScriptName.followsConvention("R_refresh.groovy")).isFalse();
        assertThat(ScriptName.followsConvention("V001__init-roles")).isFalse();
        assertThat(ScriptName.followsConvention(null)).isFalse();
    }

    @Test
    void parsesRepeatableName() {
        ScriptName name = ScriptName.parse("R__refresh-cache.groovy");

        assertThat(name.type()).isEqualTo(ScriptType.REPEATABLE);
        assertThat(name.version()).isNull();
        assertThat(name.description()).isEqualTo("refresh-cache");
    }

    @ParameterizedTest
    @ValueSource(strings = { "init.groovy", "V1_init.groovy", "V__init.groovy", "v1__init.groovy", "V1__.groovy",
            "V1__init", "R_refresh.groovy", "R1__refresh.groovy", "V1.__init.groovy", "V1__init.groovy.bak~" })
    void rejectsNamesOutsideTheConvention(String fileName) {
        assertThatExceptionOfType(ScriptValidationException.class).isThrownBy(() -> ScriptName.parse(fileName))
                .withMessageContaining(fileName);
    }

    @Test
    void rejectsTooLongDescription() {
        String fileName = "V1__" + "x".repeat(ScriptName.MAX_DESCRIPTION_LENGTH + 1) + ".groovy";

        assertThatExceptionOfType(ScriptValidationException.class).isThrownBy(() -> ScriptName.parse(fileName))
                .withMessageContaining("longer than");
        assertThat(ScriptName.parse("V1__" + "x".repeat(ScriptName.MAX_DESCRIPTION_LENGTH) + ".groovy")).isNotNull();
    }
}
