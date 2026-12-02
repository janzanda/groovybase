package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.assertj.core.api.ThrowableAssertAlternative;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;

class MasterFileScriptLocatorTest {

    private final ResourceLoader loader = new DefaultResourceLoader();

    @TempDir
    Path dir;

    private void file(String path, String content) throws IOException {
        Path file = this.dir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void master(String path, String... includes) throws IOException {
        StringBuilder xml = new StringBuilder("<groovybase>\n");
        for (String include : includes) {
            xml.append("    <include file=\"").append(include).append("\"/>\n");
        }
        file(path, xml.append("</groovybase>\n").toString());
    }

    private MasterFileScriptLocator locator(String path) {
        return new MasterFileScriptLocator(this.loader, this.dir.resolve(path).toUri().toString());
    }

    private List<String> fileNames(String path) {
        return locator(path).locate().stream().map(MigrationScript::fileName).toList();
    }

    private ThrowableAssertAlternative<ScriptValidationException> failure(String path) {
        return assertThatExceptionOfType(ScriptValidationException.class).isThrownBy(() -> locator(path).locate());
    }

    @Test
    void classpathMasterFileListsItsScriptsInItsOwnOrder() {
        MasterFileScriptLocator locator = new MasterFileScriptLocator(this.loader, "classpath:/master-test/master.xml");

        List<MigrationScript> scripts = locator.locate();

        assertThat(scripts).extracting(MigrationScript::fileName).containsExactly("b/second.groovy",
                "permissions.groovy", "a/third.groovy", "b/fourth.groovy",
                "classpath:/master-test/elsewhere/first.groovy");
        assertThat(scripts).extracting(MigrationScript::type).containsExactly(ScriptType.VERSIONED,
                ScriptType.REPEATABLE, ScriptType.VERSIONED, ScriptType.VERSIONED, ScriptType.VERSIONED);
        assertThat(scripts.get(0).location()).endsWith("/master-test/b/second.groovy");
        assertThat(scripts.get(2).location()).endsWith("/master-test/a/third.groovy");
        assertThat(scripts.get(3).location()).endsWith("/master-test/b/fourth.groovy");
        assertThat(scripts.get(4).location()).endsWith("/master-test/elsewhere/first.groovy");
        assertThat(scripts.get(2).content()).contains("log.info('third')");
        assertThat(scripts.get(2).checksum()).isEqualTo(Checksums.sha256(scripts.get(2).content()));
    }

    @Test
    void catalogKeepsTheOrderOfTheMasterFile() {
        ScriptCatalog catalog = ScriptCatalog
                .load(new MasterFileScriptLocator(this.loader, "classpath:/master-test/master.xml"));

        assertThat(catalog.scripts()).extracting(MigrationScript::id).containsExactly("P:b/second.groovy",
                "P:permissions.groovy", "P:a/third.groovy", "P:b/fourth.groovy",
                "P:classpath:/master-test/elsewhere/first.groovy");
    }

    @Test
    void masterFileInADirectoryResolvesPathsRelativeToItself() throws IOException {
        master("scripts/master.xml", "release 1.0/two.groovy", "release 1.1/master.xml", "refresh.groovy");
        master("scripts/release 1.1/master.xml", "three.groovy", "../release 1.0/one.groovy",
                "../../elsewhere/four.groovy");
        file("scripts/release 1.0/one.groovy", "println 1");
        file("scripts/release 1.0/two.groovy", "println 2");
        file("scripts/release 1.1/three.groovy", "println 3");
        file("scripts/refresh.groovy", "println 'r'");
        file("elsewhere/four.groovy", "println 4");
        file("scripts/not-listed.groovy", "println 9");

        List<MigrationScript> scripts = locator("scripts/master.xml").locate();

        assertThat(scripts).extracting(MigrationScript::fileName).containsExactly("release 1.0/two.groovy",
                "release 1.1/three.groovy", "release 1.0/one.groovy", "../elsewhere/four.groovy", "refresh.groovy");
        assertThat(scripts).extracting(MigrationScript::content).containsExactly("println 2", "println 3",
                "println 1", "println 4", "println 'r'");
    }

    @Test
    void pathWithAPrefixIsTakenAsItIs() throws IOException {
        file("other/two.groovy", "println 2");
        String other = this.dir.resolve("other/two.groovy").toUri().toString();
        master("scripts/master.xml", other, "classpath:/master-test/elsewhere/first.groovy");

        assertThat(fileNames("scripts/master.xml")).containsExactly(other,
                "classpath:/master-test/elsewhere/first.groovy");
    }

    @Test
    void masterFileInsideAJarResolvesPathsRelativeToItself() throws IOException {
        Path jar = this.dir.resolve("scripts.jar");
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream entries = new JarOutputStream(out)) {
            entry(entries, "packed/master.xml", "<groovybase><include file=\"1.1/master.xml\"/>"
                    + "<include file=\"1.0/one.groovy\"/></groovybase>");
            entry(entries, "packed/1.1/master.xml", "<groovybase><include file=\"three.groovy\"/>"
                    + "<include file=\"../1.0/two.groovy\"/></groovybase>");
            entry(entries, "packed/1.0/one.groovy", "println 1");
            entry(entries, "packed/1.0/two.groovy", "println 2");
            entry(entries, "packed/1.1/three.groovy", "println 3");
        }
        try (URLClassLoader classLoader = new URLClassLoader(new URL[] { jar.toUri().toURL() }, null)) {
            List<MigrationScript> scripts = new MasterFileScriptLocator(new DefaultResourceLoader(classLoader),
                    "classpath:/packed/master.xml").locate();

            assertThat(scripts).extracting(MigrationScript::fileName).containsExactly("1.1/three.groovy",
                    "1.0/two.groovy", "1.0/one.groovy");
            assertThat(scripts).extracting(MigrationScript::content).containsExactly("println 3", "println 2",
                    "println 1");
            assertThat(scripts.get(0).location()).startsWith("jar:file:").endsWith("!/packed/1.1/three.groovy");
            assertThat(scripts).extracting(MigrationScript::id).containsExactly("P:1.1/three.groovy",
                    "P:1.0/two.groovy", "P:1.0/one.groovy");
        }
    }

    private static void entry(JarOutputStream jar, String name, String content) throws IOException {
        jar.putNextEntry(new JarEntry(name));
        jar.write(content.getBytes(StandardCharsets.UTF_8));
        jar.closeEntry();
    }

    @Test
    void commentsAndWhiteSpaceAreIgnoredAndAnEmptyMasterFileHasNoScripts() throws IOException {
        file("empty.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<groovybase>\n  <!-- nothing yet -->\n"
                + "</groovybase>\n");

        assertThat(locator("empty.xml").locate()).isEmpty();
    }

    @Test
    void locationOfTheMasterFileNeedsAPrefix() {
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> new MasterFileScriptLocator(this.loader, "groovybase/master.xml").locate())
                .withMessageContaining("'groovybase/master.xml'").withMessageContaining("needs a prefix");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> new MasterFileScriptLocator(this.loader, this.dir.resolve("master.xml").toString())
                        .locate())
                .withMessageContaining("needs a prefix");
    }

    @Test
    void missingMasterFileIsAnError() {
        failure("no-such-master.xml").withMessageContaining("no-such-master.xml")
                .withMessageContaining("does not exist");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> new MasterFileScriptLocator(this.loader, "classpath:/no-such/master.xml").locate())
                .withMessageContaining("classpath:/no-such/master.xml").withMessageContaining("does not exist");
    }

    @Test
    void missingIncludedFileIsAnError() throws IOException {
        master("master.xml", "1.0/one.groovy");

        failure("master.xml").withMessageContaining("master.xml includes '1.0/one.groovy'")
                .withMessageContaining("does not exist");
    }

    @Test
    void missingIncludedMasterFileIsAnError() throws IOException {
        master("master.xml", "1.0/master.xml");

        failure("master.xml").withMessageContaining("includes '1.0/master.xml'")
                .withMessageContaining("does not exist");
    }

    @Test
    void wildcardIsNotExpanded() throws IOException {
        file("1.0/one.groovy", "println 1");
        master("master.xml", "1.0/*.groovy");

        failure("master.xml").withMessageContaining("includes '1.0/*.groovy'").withMessageContaining("does not exist");
    }

    @Test
    void fileIncludedTwiceIsAnError() throws IOException {
        file("one.groovy", "println 1");
        master("master.xml", "one.groovy", "sub/../one.groovy");
        Files.createDirectories(this.dir.resolve("sub"));

        failure("master.xml").withMessageContaining("one.groovy is included twice")
                .withMessageContaining("in two places");
    }

    @Test
    void fileIncludedByTwoMasterFilesIsAnError() throws IOException {
        file("one.groovy", "println 1");
        master("master.xml", "first.xml", "second.xml");
        master("first.xml", "one.groovy");
        master("second.xml", "one.groovy");

        failure("master.xml").withMessageContaining("one.groovy is included twice")
                .withMessageContaining("first.xml and by").withMessageContaining("second.xml");
    }

    @Test
    void masterFilesThatIncludeEachOtherAreAnError() throws IOException {
        master("master.xml", "sub/nested.xml");
        master("sub/nested.xml", "../master.xml");

        failure("master.xml").withMessageContaining("nested.xml includes '../master.xml', which includes it in turn")
                .withMessageContaining("master.xml -> ");
    }

    @Test
    void masterFileThatIncludesItselfIsAnError() throws IOException {
        master("master.xml", "master.xml");

        failure("master.xml").withMessageContaining("which includes it in turn");
    }

    @Test
    void pathStartingWithASlashIsAnError() throws IOException {
        file("one.groovy", "println 1");
        master("master.xml", "/one.groovy");

        failure("master.xml").withMessageContaining("'/one.groovy'")
                .withMessageContaining("must not start with a slash").withMessageContaining("classpath:/one.groovy");
    }

    @Test
    void scriptIsIdentifiedByItsPath() throws IOException {
        file("helper.groovy", "println 1");
        master("master.xml", "helper.groovy");

        List<MigrationScript> scripts = locator("master.xml").locate();

        assertThat(scripts).singleElement().satisfies(script -> {
            assertThat(script.id()).isEqualTo("P:helper.groovy");
            assertThat(script.type()).isEqualTo(ScriptType.VERSIONED);
            assertThat(script.fileName()).isEqualTo("helper.groovy");
            assertThat(script.content()).isEqualTo("println 1");
        });
    }

    @Test
    void pathOfAScriptIsTheOneTheMasterFilesSpellOut() throws IOException {
        master("scripts/master.xml", "1.0/init-roles.groovy", "1.1/master.xml", "../elsewhere/outside.groovy",
                "classpath:/master-test/free/shared.groovy");
        master("scripts/1.1/master.xml", "init-roles.groovy", "../common/./refresh.groovy", "sub/deeper.xml");
        master("scripts/1.1/sub/deeper.xml", "../../1.0/late.groovy");
        file("scripts/1.0/init-roles.groovy", "println 'a'");
        file("scripts/1.0/late.groovy", "println 'b'");
        file("scripts/1.1/init-roles.groovy", "println 'c'");
        file("scripts/common/refresh.groovy", "println 'd'");
        file("elsewhere/outside.groovy", "println 'e'");

        List<MigrationScript> scripts = locator("scripts/master.xml").locate();

        assertThat(scripts).extracting(MigrationScript::id).containsExactly("P:1.0/init-roles.groovy",
                "P:1.1/init-roles.groovy", "P:common/refresh.groovy", "P:1.0/late.groovy",
                "P:../elsewhere/outside.groovy", "P:classpath:/master-test/free/shared.groovy");
        assertThat(scripts).extracting(MigrationScript::content).containsExactly("println 'a'", "println 'c'",
                "println 'd'", "println 'b'", "println 'e'", "log.info('shared')\n");
        assertThat(scripts).extracting(MigrationScript::fileName).containsExactly("1.0/init-roles.groovy",
                "1.1/init-roles.groovy", "common/refresh.groovy", "1.0/late.groovy", "../elsewhere/outside.groovy",
                "classpath:/master-test/free/shared.groovy");
    }

    @Test
    void pathOfAScriptDoesNotDependOnWhereTheMasterFileLies() throws IOException {
        for (String root : List.of("here", "there/deeper")) {
            master(root + "/master.xml", "1.0/init.groovy", "sub/master.xml");
            master(root + "/sub/master.xml", "more.groovy");
            file(root + "/1.0/init.groovy", "println 1");
            file(root + "/sub/more.groovy", "println 2");
        }

        assertThat(locator("here/master.xml").locate()).extracting(MigrationScript::id)
                .containsExactly("P:1.0/init.groovy", "P:sub/more.groovy")
                .isEqualTo(locator("there/deeper/master.xml").locate().stream().map(MigrationScript::id).toList());
    }

    @Test
    void masterFileWithAPrefixGivesItsScriptsThatPrefix() throws IOException {
        master("master.xml", "classpath:/master-test/free/master.xml");

        assertThat(locator("master.xml").locate()).extracting(MigrationScript::id)
                .containsExactly("P:classpath:/master-test/free/shared.groovy",
                        "P:classpath:/master-test/permissions.groovy");
    }

    @Test
    void runOnChangeMakesAScriptRepeatable() throws IOException {
        file("refresh.groovy", "println 1");
        file("once.groovy", "println 2");
        file("also-once.groovy", "println 3");
        file("master.xml", "<groovybase><include file=\"refresh.groovy\" runOnChange=\"true\"/>"
                + "<include file=\"once.groovy\" runOnChange=\"false\"/><include file=\"also-once.groovy\"/>"
                + "</groovybase>");

        List<MigrationScript> scripts = locator("master.xml").locate();

        assertThat(scripts).extracting(MigrationScript::id).containsExactly("P:refresh.groovy", "P:once.groovy",
                "P:also-once.groovy");
        assertThat(scripts).extracting(MigrationScript::type).containsExactly(ScriptType.REPEATABLE,
                ScriptType.VERSIONED, ScriptType.VERSIONED);
    }

    @Test
    void nameThatLooksLikeAVersionOrARepeatableScriptIsANameLikeAnyOther() throws IOException {
        file("1.0/V001__init-roles.groovy", "println 1");
        file("1.0/R__refresh.groovy", "println 2");
        file("1.1/V001__init-roles.groovy", "println 3");
        master("master.xml", "1.0/V001__init-roles.groovy", "1.0/R__refresh.groovy", "1.1/V001__init-roles.groovy");

        List<MigrationScript> scripts = locator("master.xml").locate();

        assertThat(scripts).extracting(MigrationScript::id).containsExactly("P:1.0/V001__init-roles.groovy",
                "P:1.0/R__refresh.groovy", "P:1.1/V001__init-roles.groovy");
        assertThat(scripts).extracting(MigrationScript::type).containsOnly(ScriptType.VERSIONED);
        assertThat(ScriptCatalog.load(locator("master.xml")).size()).isEqualTo(3);
    }

    @Test
    void runOnChangeIsRejectedForAMasterFile() throws IOException {
        master("nested.xml");
        file("master.xml", "<groovybase><include file=\"nested.xml\" runOnChange=\"true\"/></groovybase>");

        failure("master.xml").withMessageContaining("runOnChange belongs to a script, but 'nested.xml' is a master"
                + " file");
    }

    @Test
    void runOnChangeMustBeTrueOrFalse() throws IOException {
        file("refresh.groovy", "println 1");
        file("master.xml", "<groovybase><include file=\"refresh.groovy\" runOnChange=\"yes\"/></groovybase>");

        failure("master.xml").withMessageContaining("runOnChange of 'refresh.groovy' must be true or false, not"
                + " 'yes'");
    }

    @Test
    void validChecksumListsTheEarlierContentsOfAScriptThatAreAccepted() throws IOException {
        String first = Checksums.sha256("println 0");
        String second = Checksums.sha256("println 1");
        file("repaired.groovy", "println 2");
        file("repaired-twice.groovy", "println 2");
        file("plain.groovy", "println 3");
        file("master.xml", "<groovybase><include file=\"repaired.groovy\" validChecksum=\"" + first.toUpperCase()
                + "\"/><include file=\"repaired-twice.groovy\" runOnChange=\"false\" validChecksum=\" " + first
                + ",\n        " + second + " \"/><include file=\"plain.groovy\"/></groovybase>");

        List<MigrationScript> scripts = locator("master.xml").locate();

        assertThat(scripts).extracting(MigrationScript::id).containsExactly("P:repaired.groovy",
                "P:repaired-twice.groovy", "P:plain.groovy");
        assertThat(scripts.get(0).validChecksums()).containsExactly(first);
        assertThat(scripts.get(1).validChecksums()).containsExactlyInAnyOrder(first, second);
        assertThat(scripts.get(2).validChecksums()).isEmpty();
        assertThat(scripts).extracting(MigrationScript::type).containsOnly(ScriptType.VERSIONED);
        // what is accepted does not change what the script itself is
        assertThat(scripts.get(0).checksum()).isEqualTo(Checksums.sha256("println 2"));
    }

    @Test
    void validChecksumIsRejectedForAMasterFile() throws IOException {
        master("nested.xml");
        file("master.xml", "<groovybase><include file=\"nested.xml\" validChecksum=\""
                + Checksums.sha256("println 1") + "\"/></groovybase>");

        failure("master.xml").withMessageContaining("validChecksum belongs to a script, but 'nested.xml' is a"
                + " master file");
    }

    @Test
    void validChecksumIsRejectedForAScriptWithRunOnChange() throws IOException {
        file("refresh.groovy", "println 2");
        file("master.xml", "<groovybase><include file=\"refresh.groovy\" runOnChange=\"true\" validChecksum=\""
                + Checksums.sha256("println 1") + "\"/></groovybase>");

        failure("master.xml").withMessageContaining("refresh.groovy")
                .withMessageContaining("cannot have a validChecksum");
    }

    @Test
    void validChecksumMustBeAChecksum() throws IOException {
        file("repaired.groovy", "println 2");
        file("master.xml", "<groovybase><include file=\"repaired.groovy\" validChecksum=\"4e11...b980\"/>"
                + "</groovybase>");

        failure("master.xml").withMessageContaining("repaired.groovy")
                .withMessageContaining("validChecksum '4e11...b980' is not a checksum");

        file("master.xml", "<groovybase><include file=\"repaired.groovy\" validChecksum=\" , \"/></groovybase>");

        failure("master.xml").withMessageContaining("validChecksum of 'repaired.groovy' is empty");
    }

    @Test
    void scriptNeedsAnExtensionAndAPathThatFitsTheChangelog() throws IOException {
        file("init-roles", "println 1");
        master("master.xml", "init-roles");

        failure("master.xml").withMessageContaining("'init-roles' has no file extension");

        String deep = "d/".repeat(95);
        file(deep + "init.groovy", "println 1");
        master("master.xml", deep + "init.groovy");

        failure("master.xml").withMessageContaining("is longer than 190 characters");
    }

    @Test
    void documentThatIsNotXmlIsAnError() throws IOException {
        file("master.xml", "one.groovy\nV2__two.groovy\n");

        failure("master.xml").withMessageContaining("master.xml is not a valid XML document");
    }

    @Test
    void documentTypeIsRejected() throws IOException {
        file("secret.txt", "secret");
        file("master.xml", "<!DOCTYPE groovybase [<!ENTITY secret SYSTEM \"secret.txt\">]>\n"
                + "<groovybase><include file=\"&secret;\"/></groovybase>");

        failure("master.xml").withMessageContaining("is not a valid XML document").withMessageContaining("DOCTYPE");
    }

    @Test
    void otherRootElementIsAnError() throws IOException {
        file("master.xml", "<databaseChangeLog><include file=\"one.groovy\"/></databaseChangeLog>");

        failure("master.xml").withMessageContaining("the root element must be <groovybase>, not <databaseChangeLog>");
    }

    @Test
    void unknownElementIsAnError() throws IOException {
        file("master.xml", "<groovybase><includeAll path=\"1.0\"/></groovybase>");

        failure("master.xml").withMessageContaining("unknown element <includeAll>");
    }

    @Test
    void unknownAttributeIsAnError() throws IOException {
        file("one.groovy", "println 1");
        file("master.xml", "<groovybase><include file=\"one.groovy\" relativeToChangelogFile=\"true\"/>"
                + "</groovybase>");

        failure("master.xml").withMessageContaining("unknown attribute 'relativeToChangelogFile' of <include>");

        file("master.xml", "<groovybase version=\"1\"><include file=\"one.groovy\"/></groovybase>");

        failure("master.xml").withMessageContaining("unknown attribute 'version' of <groovybase>");
    }

    @Test
    void includeWithoutAFileIsAnError() throws IOException {
        file("master.xml", "<groovybase><include/></groovybase>");

        failure("master.xml").withMessageContaining("<include> needs a file attribute");

        file("master.xml", "<groovybase><include file=\"  \"/></groovybase>");

        failure("master.xml").withMessageContaining("<include> needs a file attribute");
    }

    @Test
    void pathWrittenAsTextIsAnError() throws IOException {
        file("one.groovy", "println 1");
        file("master.xml", "<groovybase>one.groovy</groovybase>");

        failure("master.xml").withMessageContaining("unexpected text 'one.groovy' in <groovybase>");

        file("master.xml", "<groovybase><include file=\"one.groovy\">two.groovy</include></groovybase>");

        failure("master.xml").withMessageContaining("unexpected text 'two.groovy' in <include>");

        file("master.xml", "<groovybase><include file=\"one.groovy\"><include file=\"x\"/></include>"
                + "</groovybase>");

        failure("master.xml").withMessageContaining("unknown element <include> inside <include>");
    }
}
