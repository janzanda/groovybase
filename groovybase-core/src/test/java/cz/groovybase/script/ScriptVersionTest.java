package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ScriptVersionTest {

    @Test
    void ordersNumericallyNotAlphabetically() {
        List<String> raw = List.of("10", "9", "2", "1.10", "1.9", "1", "100", "001.2", "2_5", "2.10.1");
        List<ScriptVersion> versions = new ArrayList<>(raw.stream().map(ScriptVersion::parse).toList());

        Collections.sort(versions);

        assertThat(versions).extracting(ScriptVersion::raw)
                .containsExactly("1", "001.2", "1.9", "1.10", "2", "2_5", "2.10.1", "9", "10", "100");
        // the alphabetical order would put "10" and "100" before "2"
        assertThat(raw.stream().sorted().toList()).startsWith("001.2", "1", "1.10", "1.9", "10", "100", "2");
    }

    @Test
    void leadingZerosAndTrailingZeroSegmentsDoNotMatter() {
        assertThat(ScriptVersion.parse("001")).isEqualTo(ScriptVersion.parse("1"));
        assertThat(ScriptVersion.parse("1.0")).isEqualTo(ScriptVersion.parse("1"));
        assertThat(ScriptVersion.parse("1_0_0")).isEqualTo(ScriptVersion.parse("1"));
        assertThat(ScriptVersion.parse("001").hashCode()).isEqualTo(ScriptVersion.parse("1.0").hashCode());
        assertThat(ScriptVersion.parse("1.0")).isEqualByComparingTo(ScriptVersion.parse("1"));
        assertThat(ScriptVersion.parse("0.1")).isNotEqualTo(ScriptVersion.parse("1"));
        assertThat(ScriptVersion.parse("1.0.1")).isGreaterThan(ScriptVersion.parse("1"));
    }

    @Test
    void canonicalFormIsNormalized() {
        assertThat(ScriptVersion.parse("001").canonical()).isEqualTo("1");
        assertThat(ScriptVersion.parse("01_02").canonical()).isEqualTo("1.2");
        assertThat(ScriptVersion.parse("2.0.0").canonical()).isEqualTo("2");
        assertThat(ScriptVersion.parse("0").canonical()).isEqualTo("0");
        assertThat(ScriptVersion.parse("000.0").canonical()).isEqualTo("0");
        assertThat(ScriptVersion.parse("001").raw()).isEqualTo("001");
    }

    @Test
    void handlesSegmentsLargerThanLong() {
        ScriptVersion timestamp = ScriptVersion.parse("20261128093000123456789");
        assertThat(timestamp).isGreaterThan(ScriptVersion.parse("20261128093000123456788"));
        assertThat(timestamp.canonical()).isEqualTo("20261128093000123456789");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "a", "1.", ".1", "1..2", "1-2", "1.a", "v1", " 1" })
    void rejectsInvalidVersions(String raw) {
        assertThatIllegalArgumentException().isThrownBy(() -> ScriptVersion.parse(raw))
                .withMessageContaining("Invalid script version");
    }

    @Test
    void rejectsNull() {
        assertThatIllegalArgumentException().isThrownBy(() -> ScriptVersion.parse(null));
    }
}
