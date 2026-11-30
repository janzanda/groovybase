package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;

import org.junit.jupiter.api.Test;

class ScriptCatalogTest {

    private static MigrationScript script(String path) {
        return MigrationScript.of(path, "test:/" + path, "println '" + path + "'", false);
    }

    @Test
    void scriptsKeepTheOrderTheyWereGivenIn() {
        ScriptCatalog catalog = ScriptCatalog.of(List.of(script("ten.groovy"), script("zeta.groovy"),
                script("two.groovy"), script("alpha.groovy"), script("10/one.groovy"), script("2/one.groovy")));

        assertThat(catalog.scripts()).extracting(MigrationScript::fileName).containsExactly("ten.groovy",
                "zeta.groovy", "two.groovy", "alpha.groovy", "10/one.groovy", "2/one.groovy");
        assertThat(catalog.size()).isEqualTo(6);
    }

    @Test
    void catalogOfALocatorKeepsTheOrderOfTheLocator() {
        ScriptLocator locator = () -> List.of(script("two.groovy"), script("one.groovy"));

        assertThat(ScriptCatalog.load(locator).scripts()).extracting(MigrationScript::fileName)
                .containsExactly("two.groovy", "one.groovy");
    }

    @Test
    void sameFileNameInTwoDirectoriesIsTwoScripts() {
        ScriptCatalog catalog = ScriptCatalog.of(List.of(script("1.0/init.groovy"), script("1.1/init.groovy")));

        assertThat(catalog.scripts()).extracting(MigrationScript::id).containsExactly("P:1.0/init.groovy",
                "P:1.1/init.groovy");
    }

    @Test
    void rejectsTheSamePathTwice() {
        assertThatExceptionOfType(ScriptValidationException.class).isThrownBy(() -> ScriptCatalog.of(List.of(
                MigrationScript.of("1.0/init.groovy", "test:/a", "println 1", false),
                MigrationScript.of("1.0/init.groovy", "test:/b", "println 2", true))))
                .withMessageContaining("Duplicate script path '1.0/init.groovy'").withMessageContaining("test:/a")
                .withMessageContaining("test:/b");
    }

    @Test
    void emptyCatalogIsFine() {
        assertThat(ScriptCatalog.of(List.of()).isEmpty()).isTrue();
    }

    @Test
    void scriptCarriesChecksumAndDirective() {
        MigrationScript script = MigrationScript.of("ext.groovy", "x", "// groovybase: transactional=false\ncall()",
                false);

        assertThat(script.checksum()).isEqualTo(Checksums.sha256("// groovybase: transactional=false\ncall()"));
        assertThat(script.transactional()).isFalse();
        assertThat(script("a.groovy").transactional()).isNull();
    }
}
