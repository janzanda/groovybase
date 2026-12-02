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

class MigrationPlannerTest {

    private static final Instant AT = Instant.parse("2026-11-28T10:00:00Z");

    private static MigrationScript script(String path, String content) {
        return MigrationScript.of(path, "test:" + path, content, false);
    }

    private static MigrationScript repeatable(String path, String content) {
        return MigrationScript.of(path, "test:" + path, content, true);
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
    void everythingRunsOnAnEmptyChangelogInTheGivenOrder() {
        MigrationPlan plan = MigrationPlanner.plan(
                List.of(script("c.groovy", "c"), repeatable("refresh.groovy", "r"), script("a.groovy", "a")), Map.of(),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("c.groovy", "refresh.groovy", "a.groovy");
        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsOnly(Reason.NEW);
        assertThat(plan.upToDate()).isZero();
        assertThat(plan.warnings()).isEmpty();
        assertThat(plan.orphanedEntries()).isEmpty();
    }

    @Test
    void successfullyExecutedScriptsAreNotRunAgain() {
        MigrationScript a = script("a.groovy", "a");
        MigrationScript b = script("b.groovy", "b");
        MigrationScript refresh = repeatable("refresh.groovy", "r");

        MigrationPlan plan = MigrationPlanner.plan(List.of(a, b, refresh),
                changelog(succeeded(a), succeeded(b), succeeded(refresh)), ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
        assertThat(plan.upToDate()).isEqualTo(3);
    }

    @Test
    void onlyNewScriptsRun() {
        MigrationScript a = script("a.groovy", "a");
        MigrationScript b = script("b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(List.of(a, b), changelog(succeeded(a)), ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("b.groovy");
        assertThat(plan.upToDate()).isEqualTo(1);
        assertThat(plan.warnings()).isEmpty();
    }

    @Test
    void failedScriptIsRetriedTogetherWithTheScriptsAfterIt() {
        MigrationScript a = script("a.groovy", "a");
        MigrationScript b = script("b.groovy", "b");
        MigrationScript c = script("c.groovy", "c");

        MigrationPlan plan = MigrationPlanner.plan(List.of(a, b, c), changelog(succeeded(a), failed(b)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("b.groovy", "c.groovy");
        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsExactly(Reason.RETRY_AFTER_FAILURE,
                Reason.NEW);
    }

    @Test
    void failedScriptMayBeFixedWithoutChecksumError() {
        MigrationScript broken = script("b.groovy", "throw new RuntimeException()");
        MigrationScript fixed = script("b.groovy", "println 'fixed'");

        MigrationPlan plan = MigrationPlanner.plan(List.of(fixed), changelog(failed(broken)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsExactly(Reason.RETRY_AFTER_FAILURE);
        assertThat(plan.toRun().get(0).script().checksum()).isEqualTo(fixed.checksum());
    }

    @Test
    void modifiedScriptIsAnErrorWithPolicyFail() {
        MigrationScript original = script("a.groovy", "a");
        MigrationScript modified = script("a.groovy", "a changed");
        MigrationScript b = script("b.groovy", "b");

        assertThatExceptionOfType(ChecksumMismatchException.class)
                .isThrownBy(() -> MigrationPlanner.plan(List.of(modified, b), changelog(succeeded(original)),
                        ChecksumMismatchPolicy.FAIL))
                .withMessageContaining("a.groovy").withMessageContaining(original.checksum())
                .withMessageContaining(modified.checksum()).withMessageContaining("runOnChange=\"true\"")
                .withMessageContaining("validChecksum=");
    }

    @Test
    void modifiedScriptIsUpToDateWhereTheChecksumItWasExecutedWithIsValid() {
        MigrationScript original = script("a.groovy", "a");
        MigrationScript repaired = script("a.groovy", "a repaired").withValidChecksums(List.of(original.checksum()));
        MigrationScript b = script("b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(List.of(repaired, b), changelog(succeeded(original)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("b.groovy");
        assertThat(plan.upToDate()).isEqualTo(1);
        assertThat(plan.warnings()).isEmpty();
        assertThat(plan.orphanedEntries()).isEmpty();
    }

    @Test
    void validChecksumHelpsOnlyWhereItIsTheOneTheScriptWasExecutedWith() {
        MigrationScript original = script("a.groovy", "a");
        MigrationScript other = script("a.groovy", "something else");
        MigrationScript repaired = script("a.groovy", "a repaired").withValidChecksums(List.of(other.checksum()));

        assertThatExceptionOfType(ChecksumMismatchException.class)
                .isThrownBy(() -> MigrationPlanner.plan(List.of(repaired), changelog(succeeded(original)),
                        ChecksumMismatchPolicy.FAIL))
                .withMessageContaining("a.groovy").withMessageContaining(original.checksum());
    }

    @Test
    void scriptWithAValidChecksumIsExecutedWhereItFailedAndWhereItIsNew() {
        MigrationScript original = script("a.groovy", "a");
        MigrationScript repaired = script("a.groovy", "a repaired").withValidChecksums(List.of(original.checksum()));

        MigrationPlan whereItFailed = MigrationPlanner.plan(List.of(repaired), changelog(failed(original)),
                ChecksumMismatchPolicy.FAIL);
        MigrationPlan whereItIsNew = MigrationPlanner.plan(List.of(repaired), Map.of(), ChecksumMismatchPolicy.FAIL);
        MigrationPlan whereTheRepairedOneWasExecuted = MigrationPlanner.plan(List.of(repaired),
                changelog(succeeded(repaired)), ChecksumMismatchPolicy.FAIL);

        assertThat(whereItFailed.toRun()).extracting(PlannedScript::reason)
                .containsExactly(Reason.RETRY_AFTER_FAILURE);
        assertThat(whereItFailed.toRun().get(0).script().checksum()).isEqualTo(repaired.checksum());
        assertThat(whereItIsNew.toRun()).extracting(PlannedScript::reason).containsExactly(Reason.NEW);
        assertThat(whereTheRepairedOneWasExecuted.toRun()).isEmpty();
        assertThat(whereTheRepairedOneWasExecuted.upToDate()).isEqualTo(1);
    }

    @Test
    void modifiedScriptIsOnlyAWarningWithPolicyWarnAndIsNotRunAgain() {
        MigrationScript original = script("a.groovy", "a");
        MigrationScript modified = script("a.groovy", "a changed");
        MigrationScript b = script("b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(List.of(modified, b), changelog(succeeded(original)),
                ChecksumMismatchPolicy.WARN);

        assertThat(names(plan)).containsExactly("b.groovy");
        assertThat(plan.upToDate()).isEqualTo(1);
        assertThat(plan.warnings()).singleElement().asString().contains("a.groovy").contains("NOT executed again");
    }

    @Test
    void lineEndingChangeIsNotAModification() {
        MigrationScript unix = script("a.groovy", "def a = 1\nprintln a\n");
        MigrationScript windows = script("a.groovy", "def a = 1\r\nprintln a\r\n");

        MigrationPlan plan = MigrationPlanner.plan(List.of(windows), changelog(succeeded(unix)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
        assertThat(plan.upToDate()).isEqualTo(1);
    }

    @Test
    void changedRepeatableScriptRunsAgainAtItsPlace() {
        MigrationScript before = repeatable("refresh.groovy", "r1");
        MigrationScript after = repeatable("refresh.groovy", "r2");
        MigrationScript unchanged = repeatable("keep.groovy", "k");
        MigrationScript a = script("a.groovy", "a");
        MigrationScript b = script("b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(List.of(after, unchanged, a, b),
                changelog(succeeded(before), succeeded(unchanged), succeeded(a)), ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("refresh.groovy", "b.groovy");
        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsExactly(Reason.CHANGED, Reason.NEW);
        assertThat(plan.upToDate()).isEqualTo(2);
        assertThat(plan.warnings()).isEmpty();
    }

    @Test
    void repeatableScriptThatHasNotChangedIsNotRunAgain() {
        MigrationScript refresh = repeatable("common/refresh.groovy", "r1");

        MigrationPlan plan = MigrationPlanner.plan(List.of(refresh), changelog(succeeded(refresh)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
    }

    @Test
    void newScriptListedBeforeAnExecutedOneRunsWithAWarning() {
        MigrationScript a = script("a.groovy", "a");
        MigrationScript late = script("late.groovy", "late");
        MigrationScript refresh = repeatable("refresh.groovy", "r");
        MigrationScript b = script("b.groovy", "b");
        MigrationScript c = script("c.groovy", "c");

        MigrationPlan plan = MigrationPlanner.plan(List.of(a, late, refresh, b, c),
                changelog(succeeded(a), succeeded(b)), ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("late.groovy", "refresh.groovy", "c.groovy");
        assertThat(plan.warnings()).hasSize(2);
        assertThat(plan.warnings().get(0)).contains("late.groovy")
                .contains("listed before the already executed b.groovy").contains("out of order");
        assertThat(plan.warnings().get(1)).contains("refresh.groovy").contains("b.groovy");
    }

    @Test
    void newScriptListedAfterTheExecutedOnesIsNotOutOfOrder() {
        MigrationScript e = script("e.groovy", "e");
        MigrationScript a = script("a.groovy", "a");

        MigrationPlan plan = MigrationPlanner.plan(List.of(e, a), changelog(succeeded(e)), ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("a.groovy");
        assertThat(plan.warnings()).isEmpty();
    }

    @Test
    void failedLaterScriptDoesNotMakeANewOneOutOfOrder() {
        MigrationScript a = script("a.groovy", "a");
        MigrationScript b = script("b.groovy", "b");
        MigrationScript c = script("c.groovy", "c");

        MigrationPlan plan = MigrationPlanner.plan(List.of(a, b, c), changelog(succeeded(a), failed(c)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("b.groovy", "c.groovy");
        assertThat(plan.warnings()).isEmpty();
    }

    @Test
    void changelogEntriesWithoutScriptAreReportedButHarmless() {
        MigrationScript removed = script("removed.groovy", "x");
        MigrationScript removedRepeatable = repeatable("gone.groovy", "x");
        MigrationScript b = script("b.groovy", "b");

        MigrationPlan plan = MigrationPlanner.plan(List.of(b),
                changelog(succeeded(removed), succeeded(removedRepeatable), succeeded(b)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(plan.toRun()).isEmpty();
        assertThat(plan.orphanedEntries()).containsExactly("P:gone.groovy", "P:removed.groovy");
        assertThat(plan.warnings()).isEmpty();
    }

    @Test
    void sameFileNameInAnotherDirectoryIsAnotherScript() {
        MigrationScript original = script("1.0/init.groovy", "a");
        MigrationScript modified = script("1.0/init.groovy", "a changed");
        MigrationScript sameNameElsewhere = script("1.1/init.groovy", "b");

        MigrationPlan unchanged = MigrationPlanner.plan(List.of(original, sameNameElsewhere),
                changelog(succeeded(original)), ChecksumMismatchPolicy.FAIL);

        assertThat(names(unchanged)).containsExactly("1.1/init.groovy");
        assertThat(unchanged.upToDate()).isEqualTo(1);
        assertThat(unchanged.warnings()).isEmpty();
        assertThatExceptionOfType(ChecksumMismatchException.class)
                .isThrownBy(() -> MigrationPlanner.plan(List.of(modified), changelog(succeeded(original)),
                        ChecksumMismatchPolicy.FAIL))
                .withMessageContaining("1.0/init.groovy");
    }

    @Test
    void movedOrRenamedScriptIsANewScriptAndLeavesAnOrphanedEntry() {
        MigrationScript before = script("1.0/init.groovy", "a");
        MigrationScript moved = script("setup/init.groovy", "a");
        MigrationScript renamed = script("1.0/init-roles.groovy", "a");

        MigrationPlan plan = MigrationPlanner.plan(List.of(moved, renamed), changelog(succeeded(before)),
                ChecksumMismatchPolicy.FAIL);

        assertThat(names(plan)).containsExactly("setup/init.groovy", "1.0/init-roles.groovy");
        assertThat(plan.toRun()).extracting(PlannedScript::reason).containsOnly(Reason.NEW);
        assertThat(plan.orphanedEntries()).containsExactly("P:1.0/init.groovy");
    }
}
