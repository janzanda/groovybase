package cz.groovybase.targets;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The runner is built on the types of this package. If one of them needed the runner in turn, the two
 * packages could not be told apart any more.
 */
class TargetsPackageTest {

    /** A class file names every class it uses, with slashes in place of the dots. */
    private static final String RUNNER_PACKAGE = "cz/groovybase/runner/";

    @Test
    void noClassOfThePackageUsesAClassOfTheRunnerPackage() throws Exception {
        Path classes = Path.of(MigrationTarget.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<Path> classFiles;
        try (Stream<Path> files = Files.list(classes.resolve("cz/groovybase/targets"))) {
            classFiles = files.filter(file -> file.getFileName().toString().endsWith(".class")).toList();
        }

        assertThat(classFiles).extracting(file -> file.getFileName().toString()).contains("MigrationTarget.class",
                "MigrationTargetProvider.class", "TargetSettings.class");
        for (Path classFile : classFiles) {
            String content = new String(Files.readAllBytes(classFile), StandardCharsets.ISO_8859_1);
            assertThat(content.contains(RUNNER_PACKAGE)).as("%s uses a class of the runner package",
                    classFile.getFileName()).isFalse();
        }
    }
}
