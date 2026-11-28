package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import cz.groovybase.runner.FailureKind;
import cz.groovybase.runner.MigrationResult;
import cz.groovybase.runner.MigrationResult.Outcome;

class ExitCodesTest {

    private static MigrationResult result(Outcome outcome, FailureKind kind) {
        return new MigrationResult(outcome, kind, List.of(), null, null, null, Duration.ZERO);
    }

    @Test
    void successAndSkippedRunExitWithZero() {
        assertThat(ExitCodes.of(result(Outcome.SUCCESS, null))).isZero();
        assertThat(ExitCodes.of(result(Outcome.SKIPPED, null))).isZero();
    }

    @Test
    void everyKindOfFailureHasItsOwnNonZeroCode() {
        assertThat(ExitCodes.of(result(Outcome.FAILED, FailureKind.SCRIPT))).isEqualTo(1);
        assertThat(ExitCodes.of(result(Outcome.FAILED, FailureKind.VALIDATION))).isEqualTo(2);
        assertThat(ExitCodes.of(result(Outcome.FAILED, FailureKind.DEPENDENCY_TIMEOUT))).isEqualTo(3);
        assertThat(ExitCodes.of(result(Outcome.FAILED, FailureKind.LOCK_TIMEOUT))).isEqualTo(4);
        assertThat(ExitCodes.of(result(Outcome.FAILED, FailureKind.LOCK_LOST))).isEqualTo(5);
        assertThat(ExitCodes.of(result(Outcome.FAILED, FailureKind.ERROR))).isEqualTo(6);
    }
}
