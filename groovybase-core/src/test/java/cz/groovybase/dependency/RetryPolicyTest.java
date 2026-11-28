package cz.groovybase.dependency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    @Test
    void delaysGrowExponentiallyUpToTheMaximum() {
        RetryPolicy policy = new RetryPolicy(Duration.ofSeconds(1), 2.0, Duration.ofSeconds(30));

        assertThat(IntStream.rangeClosed(1, 8).mapToObj(policy::delayAfter).map(Duration::toSeconds))
                .containsExactly(1L, 2L, 4L, 8L, 16L, 30L, 30L, 30L);
        assertThat(policy.delayAfter(10_000)).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void multiplierOneGivesAFixedInterval() {
        RetryPolicy policy = new RetryPolicy(Duration.ofMillis(250), 1.0, Duration.ofMillis(250));

        assertThat(policy.delayAfter(1)).isEqualTo(Duration.ofMillis(250));
        assertThat(policy.delayAfter(50)).isEqualTo(Duration.ofMillis(250));
    }

    @Test
    void fractionalMultiplier() {
        RetryPolicy policy = new RetryPolicy(Duration.ofMillis(100), 1.5, Duration.ofSeconds(10));

        assertThat(policy.delayAfter(1)).isEqualTo(Duration.ofMillis(100));
        assertThat(policy.delayAfter(2)).isEqualTo(Duration.ofMillis(150));
        assertThat(policy.delayAfter(3)).isEqualTo(Duration.ofMillis(225));
    }

    @Test
    void rejectsInvalidSettings() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(Duration.ZERO, 2.0, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(Duration.ofSeconds(1), 0.5, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(Duration.ofSeconds(2), 2.0, Duration.ofSeconds(1)));
    }
}
