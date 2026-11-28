package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

class ResourceScriptLocatorTest {

    private final PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

    @Test
    void findsScriptsOnTheClasspath() {
        List<MigrationScript> scripts = new ResourceScriptLocator(this.resolver,
                List.of("classpath*:/locator-test/*.groovy")).locate();

        assertThat(scripts).extracting(MigrationScript::fileName).containsExactlyInAnyOrder("V1__first.groovy",
                "R__refresh.groovy");
        MigrationScript first = scripts.stream().filter(s -> s.fileName().startsWith("V1")).findFirst().orElseThrow();
        assertThat(first.content()).contains("log.info('first')");
        assertThat(first.location()).endsWith("/locator-test/V1__first.groovy");
        assertThat(first.checksum()).isEqualTo(Checksums.sha256(first.content()));
    }

    @Test
    void missingLocationYieldsNoScripts() {
        assertThat(new ResourceScriptLocator(this.resolver, List.of("classpath*:/no-such-dir/*.groovy")).locate())
                .isEmpty();
    }

    @Test
    void findsScriptsInADirectory(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("V2__second.groovy"), "println 2");
        Files.writeString(dir.resolve("notes.txt"), "not a script");

        List<MigrationScript> scripts = new ResourceScriptLocator(this.resolver,
                List.of("classpath*:/locator-test/*.groovy", dir.toUri() + "*.groovy")).locate();

        assertThat(scripts).extracting(MigrationScript::fileName).containsExactlyInAnyOrder("V1__first.groovy",
                "R__refresh.groovy", "V2__second.groovy");
    }

    @Test
    void sameResourceMatchedByTwoPatternsIsOneScript() {
        List<MigrationScript> scripts = new ResourceScriptLocator(this.resolver,
                List.of("classpath*:/locator-test/*.groovy", "classpath*:/locator-test/V*.groovy")).locate();

        assertThat(scripts).hasSize(2);
        assertThat(ScriptCatalog.of(scripts).size()).isEqualTo(2);
    }

    @Test
    void fileWithInvalidNameIsAnError(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("helper.groovy"), "println 1");

        ResourceScriptLocator locator = new ResourceScriptLocator(this.resolver, List.of(dir.toUri() + "*.groovy"));

        assertThatExceptionOfType(ScriptValidationException.class).isThrownBy(locator::locate)
                .withMessageContaining("helper.groovy");
    }
}
