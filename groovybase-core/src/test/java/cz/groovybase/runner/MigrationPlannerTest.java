package cz.groovybase.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.runner.PlannedScript.Reason;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptCatalog;

class MigrationPlannerTest {

    private static final Instant AT = Instant.parse("2026-11-28T10:00:00Z");

    private static MigrationScript script(String fileName, String content) {
        return MigrationScript.of(fileName, "test:" + fileName, content);
    }

    private static List<MigrationScript> ordered(MigrationScript... scripts) {
        return ScriptCatalog.of(List.of(scripts)).scripts();
    }

    private static Map<String, ChangelogEntry> changelog(ChangelogEntry... entries) {
        Map<String, ChangelogEntry> map = new LinkedHashMap<>();
        for (ChangelogEntry entry : entries) {
            map.put(entry.scriptId(), entry);
        }
        return map;
    }

    private static ChangelogEntry succeeded(MigrationScript script) {
        return ChangelogEntry.success(script, AT, 1, "host");
    }

    private static ChangelogEntry failed(MigrationScript script) {
        return ChangelogEntry.failure(script, AT, 1, "boom", "host");
    }

    private static List<String> names(MigrationPlan plan) {
        return plan.toRun().stream().map(item -> item.script().fileName()).toList();
    }

    @Test
    void everythingRunsOnAnEmptyChangelogVersionedFirst() {
        MigrationPlan plan = MigrationPlanner.plan(
                ordered(script("R__refresh.groovy", "r"), script("V10__c.groovy", "c"), script("V2__b.groovy", "b"),
                        script("V1__a.groovy", "a")),
                Map.of(), ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("V1__a.groovy", "V2__b.groovy", "V10__c.groovy", "R__refresh.groovy");
        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsOnly(Reason.NEW);
        assertThat(plan.upToDate()).isZero();
        assertThat(plan.warnings()).isEmpty();
        assertThat(plan.orphanedEntries()).isEmpty();
    }

    @Test
    void successfullyExecutedScriptsAreNotRunAgain() {
        MigrationScript v1 = script("V1__a.groovy", "a");
        MigrationScript v2 = script("V2__b.groovy", "b");
        MigrationScript repeatable = script("R__refresh.groovy", "r");

        MigrationPlan plan = MigrationPlanner.plan(ordered(v1, v2, repeatable),
                changelog(succeeded(v1), succeeded(v2), succeeded(repeatable)), ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
        assertThat(plan.upToDate()).isEqualTo(3);
    }

    @Test
    void onlyNewScriptsRun() {
        MigrationScript v1 = script("V1__a.groovy", "a");
        MigrationScript v2 = script("V2__b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(ordered(v1, v2), changelog(succeeded(v1)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("V2__b.groovy");
        assertThat(plan.upToDate()).isEqualTo(1);
        assertThat(plan.warnings()).isEmpty();
    }

    @Test
    void failedScriptIsRetriedTogetherWithTheScriptsAfterIt() {
        MigrationScript v1 = script("V1__a.groovy", "a");
        MigrationScript v2 = script("V2__b.groovy", "b");
        MigrationScript v3 = script("V3__c.groovy", "c");

        MigrationPlan plan = MigrationPlanner.plan(ordered(v1, v2, v3), changelog(succeeded(v1), failed(v2)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("V2__b.groovy", "V3__c.groovy");
        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsExactly(Reason.RETRY_AFTER_FAILURE,
                Reason.NEW);
    }

    @Test
    void failedScriptMayBeFixedWithoutChecksumError() {
        MigrationScript broken = script("V2__b.groovy", "throw new RuntimeException()");
        MigrationScript fixed = script("V2__b.groovy", "println 'fixed'");

        MigrationPlan plan = MigrationPlanner.plan(ordered(fixed), changelog(failed(broken)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsExactly(Reason.RETRY_AFTER_FAILURE);
        assertThat(plan.toRun().get(0).script().checksum()).isEqualTo(fixed.checksum());
    }

    @Test
    void modifiedVersionedScriptIsAnErrorWithPolicyFail() {
        MigrationScript original = script("V1__a.groovy", "a");
        MigrationScript modified = script("V1__a.groovy", "a changed");
        MigrationScript v2 = script("V2__b.groovy", "b");

        assertThatExceptionOfType(ChecksumMismatchException.class)
                .isThrownBy(() -> MigrationPlanner.plan(ordered(modified, v2), changelog(succeeded(original)),
                        ChecksumMismatchPolicy.FAIL))
                .withMessageContaining("V1__a.groovy").withMessageContaining(original.checksum())
                .withMessageContaining(modified.checksum());
    }

    @Test
    void modifiedVersionedScriptIsOnlyAWarningWithPolicyWarnAndIsNotRunAgain() {
        MigrationScript original = script("V1__a.groovy", "a");
        MigrationScript modified = script("V1__a.groovy", "a changed");
        MigrationScript v2 = script("V2__b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(ordered(modified, v2), changelog(succeeded(original)),
                ChecksumMismatchPolicy.WARN);

        assertThat(names(plan)).containsExactly("V2__b.groovy");
        assertThat(plan.upToDate()).isEqualTo(1);
        assertThat(plan.warnings()).singleElement().asString().contains("V1__a.groovy").contains("NOT executed again");
    }

    @Test
    void lineEndingChangeIsNotAModification() {
        MigrationScript unix = script("V1__a.groovy", "def a = 1\nprintln a\n");
        MigrationScript windows = script("V1__a.groovy", "def a = 1\r\nprintln a\r\n");

        MigrationPlan plan = MigrationPlanner.plan(ordered(windows), changelog(succeeded(unix)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
        assertThat(plan.upToDate()).isEqualTo(1);
    }

    @Test
    void renamingTheDescriptionOfAnExecutedScriptIsNotAModification() {
        MigrationScript original = script("V1__init.groovy", "a");
        MigrationScript renamed = script("V001__init-roles.groovy", "a");

        MigrationPlan plan = MigrationPlanner.plan(ordered(renamed), changelog(succeeded(original)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
    }

    @Test
    void changedRepeatableScriptRunsAgainAfterVersionedOnes() {
        MigrationScript v1 = script("V1__a.groovy", "a");
        MigrationScript v2 = script("V2__b.groovy", "b");
        MigrationScript unchanged = script("R__keep.groovy", "k");
        MigrationScript before = script("R__refresh.groovy", "r1");
        MigrationScript after = script("R__refresh.groovy", "r2");

        MigrationPlan plan = MigrationPlanner.plan(ordered(after, unchanged, v2, v1),
                changelog(succeeded(v1), succeeded(unchanged), succeeded(before)), ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("V2__b.groovy", "R__refresh.groovy");
        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsExactly(Reason.NEW, Reason.CHANGED);
        assertThat(plan.upToDate()).isEqualTo(2);
    }

    @Test
    void scriptWithLowerVersionThanExecutedOnesRunsWithAWarning() {
        MigrationScript v1 = script("V1__a.groovy", "a");
        MigrationScript v2 = script("V2__late.groovy", "late");
        MigrationScript v3 = script("V3__c.groovy", "c");
        MigrationScript v4 = script("V4__d.groovy", "d");

        MigrationPlan plan = MigrationPlanner.plan(ordered(v1, v2, v3, v4), changelog(succeeded(v1), succeeded(v3)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("V2__late.groovy", "V4__d.groovy");
        assertThat(plan.warnings()).singleElement().asString().contains("V2__late.groovy").contains("V3__c.groovy")
                .contains("out of order");
    }

    @Test
    void failedHigherVersionDoesNotMakeLowerNewScriptOutOfOrder() {
        MigrationScript v1 = script("V1__a.groovy", "a");
        MigrationScript v2 = script("V2__b.groovy", "b");
        MigrationScript v3 = script("V3__c.groovy", "c");

        MigrationPlan plan = MigrationPlanner.plan(ordered(v1, v2, v3), changelog(succeeded(v1), failed(v3)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("V2__b.groovy", "V3__c.groovy");
        assertThat(plan.warnings()).isEmpty();
    }

    @Test
    void changelogEntriesWithoutScriptAreReportedButHarmless() {
        MigrationScript removed = script("V1__removed.groovy", "x");
        MigrationScript removedRepeatable = script("R__gone.groovy", "x");
        MigrationScript v2 = script("V2__b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(ordered(v2),
                changelog(succeeded(removed), succeeded(removedRepeatable), succeeded(v2)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
        assertThat(plan.orphanedEntries()).containsExactly("R:gone", "V:1");
        assertThat(plan.warnings()).isEmpty();
    }
}
