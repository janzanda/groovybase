package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;

import org.junit.jupiter.api.Test;

class ScriptCatalogTest {

    private static MigrationScript script(String fileName) {
        return MigrationScript.of(fileName, "test:/" + fileName, "println '" + fileName + "'");
    }

    @Test
    void ordersVersionedByVersionThenRepeatableByDescription() {
        ScriptCatalog catalog = ScriptCatalog.of(List.of(script("R__zeta.groovy"), script("V10__ten.groovy"),
                script("V2__two.groovy"), script("R__alpha.groovy"), script("V1.5__one-five.groovy"),
                script("V001__one.groovy")));

        assertThat(catalog.scripts()).extracting(MigrationScript::fileName).containsExactly("V001__one.groovy",
                "V1.5__one-five.groovy", "V2__two.groovy", "V10__ten.groovy", "R__alpha.groovy", "R__zeta.groovy");
        assertThat(catalog.size()).isEqualTo(6);
    }

    @Test
    void listedOrderIsKeptWhenAskedFor() {
        ScriptCatalog catalog = ScriptCatalog.of(List.of(script("V10__ten.groovy"), script("R__zeta.groovy"),
                script("V2__two.groovy"), script("R__alpha.groovy")), ScriptOrder.AS_LISTED);

        assertThat(catalog.order()).isEqualTo(ScriptOrder.AS_LISTED);
        assertThat(catalog.scripts()).extracting(MigrationScript::fileName).containsExactly("V10__ten.groovy",
                "R__zeta.groovy", "V2__two.groovy", "R__alpha.groovy");
    }

    @Test
    void catalogIsOrderedByVersionUnlessToldOtherwise() {
        ScriptLocator locator = () -> List.of(script("V2__two.groovy"), script("V1__one.groovy"));

        assertThat(ScriptCatalog.of(List.of()).order()).isEqualTo(ScriptOrder.BY_VERSION);
        assertThat(ScriptCatalog.load(locator).order()).isEqualTo(ScriptOrder.BY_VERSION);
        assertThat(ScriptCatalog.load(locator).scripts()).extracting(MigrationScript::fileName)
                .containsExactly("V1__one.groovy", "V2__two.groovy");
    }

    @Test
    void duplicateVersionIsRejectedInListedOrderToo() {
        assertThatExceptionOfType(ScriptValidationException.class).isThrownBy(() -> ScriptCatalog
                .of(List.of(script("V1__a.groovy"), script("V2__b.groovy"), script("V001__c.groovy")),
                        ScriptOrder.AS_LISTED))
                .withMessageContaining("Duplicate script version 1");
    }

    @Test
    void scriptsIdentifiedByTheirPathNeedAListedOrder() {
        MigrationScript byPath = MigrationScript.ofPath("1.0/init.groovy", "test:/1.0/init.groovy", "println 1", false);

        assertThat(ScriptCatalog.of(List.of(script("V1__a.groovy"), byPath), ScriptOrder.AS_LISTED).scripts())
                .extracting(MigrationScript::id).containsExactly("V:1", "P:1.0/init.groovy");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> ScriptCatalog.of(List.of(script("V1__a.groovy"), byPath)))
                .withMessageContaining("1.0/init.groovy").withMessageContaining("has no version to be ordered by");
    }

    @Test
    void rejectsTheSamePathTwice() {
        assertThatExceptionOfType(ScriptValidationException.class).isThrownBy(() -> ScriptCatalog.of(List.of(
                MigrationScript.ofPath("1.0/init.groovy", "test:/a", "println 1", false),
                MigrationScript.ofPath("1.0/init.groovy", "test:/b", "println 2", true)), ScriptOrder.AS_LISTED))
                .withMessageContaining("Duplicate script path '1.0/init.groovy'").withMessageContaining("test:/a")
                .withMessageContaining("test:/b");
    }

    @Test
    void identityIsTheNormalizedVersion() {
        assertThat(script("V001__init-roles.groovy").id()).isEqualTo("V:1");
        assertThat(script("V1_2__x.groovy").id()).isEqualTo("V:1.2");
        assertThat(script("R__refresh.groovy").id()).isEqualTo("R:refresh");
    }

    @Test
    void rejectsDuplicateVersionEvenWhenWrittenDifferently() {
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> ScriptCatalog.of(List.of(script("V1__a.groovy"), script("V001__b.groovy"))))
                .withMessageContaining("Duplicate script version 1").withMessageContaining("V1__a.groovy")
                .withMessageContaining("V001__b.groovy");
        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> ScriptCatalog.of(List.of(script("V1.0__a.groovy"), script("V1__b.groovy"))));
    }

    @Test
    void rejectsDuplicateRepeatable() {
        MigrationScript first = MigrationScript.of("R__refresh.groovy", "jar-a", "println 1");
        MigrationScript second = MigrationScript.of("R__refresh.groovy", "jar-b", "println 2");

        assertThatExceptionOfType(ScriptValidationException.class)
                .isThrownBy(() -> ScriptCatalog.of(List.of(first, second)))
                .withMessageContaining("Duplicate repeatable script 'refresh'");
    }

    @Test
    void emptyCatalogIsFine() {
        assertThat(ScriptCatalog.of(List.of()).isEmpty()).isTrue();
    }

    @Test
    void scriptCarriesChecksumAndDirective() {
        MigrationScript script = MigrationScript.of("V3__ext.groovy", "x", "// groovybase: transactional=false\ncall()");

        assertThat(script.checksum()).isEqualTo(Checksums.sha256("// groovybase: transactional=false\ncall()"));
        assertThat(script.transactional()).isFalse();
        assertThat(script("V1__a.groovy").transactional()).isNull();
    }
}
