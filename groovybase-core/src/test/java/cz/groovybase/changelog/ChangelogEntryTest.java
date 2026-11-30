package cz.groovybase.changelog;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import cz.groovybase.script.MigrationScript;

class ChangelogEntryTest {

    private static final MigrationScript SCRIPT = MigrationScript.of("V1__a.groovy", "test:V1__a.groovy", "x");

    private static ChangelogEntry failure(String errorMessage) {
        return ChangelogEntry.failure(SCRIPT, Instant.now(), 1, errorMessage, "host");
    }

    @Test
    void entryWithAShortErrorMessageIsItsOwnShortForm() {
        ChangelogEntry failure = failure("x".repeat(ChangelogEntry.SHORT_ERROR_LENGTH));
        ChangelogEntry success = ChangelogEntry.success(SCRIPT, Instant.now(), 1, "host");

        assertThat(failure.withShortErrorMessage()).isSameAs(failure);
        assertThat(success.withShortErrorMessage()).isSameAs(success);
    }

    @Test
    void shortFormCutsTheErrorMessageAndKeepsTheRest() {
        ChangelogEntry failure = failure("x".repeat(1500));

        ChangelogEntry shortened = failure.withShortErrorMessage();

        assertThat(shortened.errorMessage()).isEqualTo("x".repeat(ChangelogEntry.SHORT_ERROR_LENGTH - 3) + "...");
        assertThat(shortened).usingRecursiveComparison().ignoringFields("errorMessage").isEqualTo(failure);
    }

    @Test
    void shortFormDoesNotSplitACharacterOfTwoCodeUnits() {
        // 496 characters, then pairs: the cut at 497 would fall between the two halves of the first pair
        ChangelogEntry failure = failure("x".repeat(496) + "\uD83D\uDE00".repeat(100));

        assertThat(failure.withShortErrorMessage().errorMessage()).isEqualTo("x".repeat(496) + "...");
    }
}
