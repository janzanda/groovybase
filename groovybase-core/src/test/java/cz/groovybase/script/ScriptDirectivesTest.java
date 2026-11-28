package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.api.Test;

class ScriptDirectivesTest {

    @Test
    void noDirectiveMeansDefault() {
        assertThat(ScriptDirectives.parse("V1__a.groovy", "// just a comment\nprintln 1\n").transactional()).isNull();
        assertThat(ScriptDirectives.parse("V1__a.groovy", "").transactional()).isNull();
    }

    @Test
    void readsTransactionalDirective() {
        assertThat(ScriptDirectives.parse("V1__a.groovy", "// groovybase: transactional=false\nprintln 1")
                .transactional()).isFalse();
        assertThat(ScriptDirectives.parse("V1__a.groovy", "//groovybase:transactional = TRUE\r\nprintln 1")
                .transactional()).isTrue();
    }

    @Test
    void directiveMayFollowBlankLinesAndOtherComments() {
        String content = "\n// Calls an external service, must not hold a transaction\n\n"
                + "//   groovybase:  transactional=false  \nprintln 1\n";

        assertThat(ScriptDirectives.parse("V1__a.groovy", content).transactional()).isFalse();
    }

    @Test
    void directiveAfterTheFirstLineOfCodeIsIgnored() {
        String content = "println 1\n// groovybase: transactional=false\n";

        assertThat(ScriptDirectives.parse("V1__a.groovy", content).transactional()).isNull();
    }

    @Test
    void rejectsUnknownDirective() {
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> ScriptDirectives.parse("V1__a.groovy", "// groovybase: transactinal=false\n"))
                .withMessageContaining("V1__a.groovy").withMessageContaining("transactinal");
    }

    @Test
    void rejectsInvalidValue() {
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> ScriptDirectives.parse("V1__a.groovy", "// groovybase: transactional=no\n"))
                .withMessageContaining("true or false");
    }

    @Test
    void rejectsMalformedDirective() {
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> ScriptDirectives.parse("V1__a.groovy", "// groovybase: transactional\n"))
                .withMessageContaining("malformed");
    }
}
