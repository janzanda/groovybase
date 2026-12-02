package cz.groovybase;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The packages of this module build on each other in one direction. Two packages that import each other
 * are one package in two directories: neither can be read, changed or moved without the other.
 */
class PackageDependencyTest {

    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([a-z][a-z0-9_.]*)\\s*;", Pattern.MULTILINE);

    private static final Pattern IMPORT = Pattern.compile(
            "^import\\s+(?:static\\s+)?(cz\\.groovybase(?:\\.[a-z][a-z0-9_]*)*)\\.[A-Z]", Pattern.MULTILINE);

    @Test
    void packagesDoNotImportEachOtherInACircle() throws IOException {
        Map<String, Set<String>> imports = importsOfThePackages(Path.of("src/main/java"));

        assertThat(imports.keySet()).contains("cz.groovybase.changelog", "cz.groovybase.jdbc", "cz.groovybase.lock",
                "cz.groovybase.runner", "cz.groovybase.script", "cz.groovybase.targets");
        assertThat(circles(imports)).isEmpty();
    }

    /** For every package of the source tree: the other packages of groovybase its files import. */
    private static Map<String, Set<String>> importsOfThePackages(Path sources) throws IOException {
        Map<String, Set<String>> imports = new TreeMap<>();
        List<Path> files;
        try (Stream<Path> tree = Files.walk(sources)) {
            files = tree.filter(file -> file.getFileName().toString().endsWith(".java")).toList();
        }
        for (Path file : files) {
            String source = Files.readString(file);
            Matcher declaration = PACKAGE.matcher(source);
            assertThat(declaration.find()).as("%s declares its package", file).isTrue();
            Set<String> imported = imports.computeIfAbsent(declaration.group(1), name -> new TreeSet<>());
            Matcher statement = IMPORT.matcher(source);
            while (statement.find()) {
                if (!statement.group(1).equals(declaration.group(1))) {
                    imported.add(statement.group(1));
                }
            }
        }
        return imports;
    }

    /** For every package that its own imports lead back to: the shortest way round, as {@code a -> b -> a}. */
    private static List<String> circles(Map<String, Set<String>> imports) {
        List<String> circles = new ArrayList<>();
        for (String start : imports.keySet()) {
            Map<String, String> cameFrom = new HashMap<>();
            Deque<String> queue = new ArrayDeque<>(List.of(start));
            while (!queue.isEmpty()) {
                String current = queue.removeFirst();
                for (String next : imports.getOrDefault(current, Set.of())) {
                    if (next.equals(start)) {
                        StringBuilder circle = new StringBuilder(start);
                        for (String step = current; step != null; step = cameFrom.get(step)) {
                            circle.insert(0, step + " -> ");
                        }
                        circles.add(circle.toString());
                        queue.clear();
                        break;
                    }
                    if (!next.equals(start) && !cameFrom.containsKey(next)) {
                        cameFrom.put(next, current);
                        queue.addLast(next);
                    }
                }
            }
        }
        return circles;
    }
}
