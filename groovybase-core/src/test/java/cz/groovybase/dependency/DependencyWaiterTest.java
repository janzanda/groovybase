package cz.groovybase.dependency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class DependencyWaiterTest {

    private static final RetryPolicy POLICY = new RetryPolicy(Duration.ofMillis(100), 2.0, Duration.ofSeconds(1));

    private final FakeTiming timing = new FakeTiming();

    /** A check that becomes available at the given attempt and remembers when it was called. */
    private final class Probe implements DependencyCheck {

        private final String name;

        private final int availableAtAttempt;

        private final RetryPolicy policy;

        private final List<Long> attemptsAtMillis = new ArrayList<>();

        Probe(String name, int availableAtAttempt, RetryPolicy policy) {
            this.name = name;
            this.availableAtAttempt = availableAtAttempt;
            this.policy = policy;
        }

        @Override
        public String name() {
            return this.name;
        }

        @Override
        public RetryPolicy retryPolicy() {
            return this.policy;
        }

        @Override
        public DependencyStatus check() {
            this.attemptsAtMillis.add(DependencyWaiterTest.this.timing.millis());
            return this.attemptsAtMillis.size() >= this.availableAtAttempt ? DependencyStatus.up()
                    : DependencyStatus.down("attempt " + this.attemptsAtMillis.size() + " refused");
        }
    }

    private DependencyWaiter waiter(Duration timeout, DependencyCheck... checks) {
        return new DependencyWaiter(List.of(checks), timeout, this.timing);
    }

    @Test
    void noDependenciesMeansNoWaiting() {
        waiter(Duration.ofMinutes(5)).await();

        assertThat(this.timing.millis()).isZero();
    }

    @Test
    void availableDependencyIsCheckedOnce() {
        Probe probe = new Probe("api", 1, POLICY);

        waiter(Duration.ofMinutes(5), probe).await();

        assertThat(probe.attemptsAtMillis).containsExactly(0L);
        assertThat(this.timing.millis()).isZero();
    }

    @Test
    void retriesWithExponentialBackoffUntilAvailable() {
        Probe probe = new Probe("api", 7, POLICY);

        waiter(Duration.ofMinutes(5), probe).await();

        // pauses 100, 200, 400, 800, 1000 (cap), 1000 (cap)
        assertThat(probe.attemptsAtMillis).containsExactly(0L, 100L, 300L, 700L, 1500L, 2500L, 3500L);
    }

    @Test
    void timesOutAndNamesWhatIsMissing() {
        Probe up = new Probe("database-proxy", 2, POLICY);
        Probe down = new Probe("identity-service", Integer.MAX_VALUE, POLICY);

        assertThatExceptionOfType(DependencyTimeoutException.class)
                .isThrownBy(() -> waiter(Duration.ofSeconds(2), up, down).await())
                .withMessageContaining("identity-service").withMessageContaining("refused")
                .withMessageContaining("PT2S")
                .satisfies(ex -> assertThat(ex.unavailable()).containsExactly("identity-service"))
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("database-proxy"));

        // attempts at 0, 100, 300, 700, 1500; the next one (2500) would start after the timeout
        assertThat(down.attemptsAtMillis).containsExactly(0L, 100L, 300L, 700L, 1500L);
        assertThat(this.timing.millis()).isEqualTo(2000L);
        assertThat(up.attemptsAtMillis).containsExactly(0L, 100L);
    }

    @Test
    void zeroTimeoutStillChecksOnce() {
        Probe up = new Probe("api", 1, POLICY);
        Probe down = new Probe("broker", 2, POLICY);

        assertThatCode(() -> waiter(Duration.ZERO, up).await()).doesNotThrowAnyException();
        assertThatExceptionOfType(DependencyTimeoutException.class)
                .isThrownBy(() -> waiter(Duration.ZERO, down).await());
        assertThat(down.attemptsAtMillis).hasSize(1);
    }

    @Test
    void everyDependencyFollowsItsOwnSchedule() {
        Probe fast = new Probe("fast", 4, new RetryPolicy(Duration.ofMillis(50), 1.0, Duration.ofMillis(50)));
        Probe slow = new Probe("slow", 3, new RetryPolicy(Duration.ofMillis(400), 2.0, Duration.ofSeconds(10)));

        waiter(Duration.ofMinutes(1), fast, slow).await();

        assertThat(fast.attemptsAtMillis).containsExactly(0L, 50L, 100L, 150L);
        assertThat(slow.attemptsAtMillis).containsExactly(0L, 400L, 1200L);
    }

    @Test
    void exceptionFromACheckCountsAsUnavailable() {
        List<Long> attempts = new ArrayList<>();
        DependencyCheck throwing = new DependencyCheck() {

            @Override
            public String name() {
                return "flaky";
            }

            @Override
            public RetryPolicy retryPolicy() {
                return POLICY;
            }

            @Override
            public DependencyStatus check() throws Exception {
                attempts.add(DependencyWaiterTest.this.timing.millis());
                if (attempts.size() < 3) {
                    throw new java.net.ConnectException("Connection refused");
                }
                return DependencyStatus.up();
            }
        };

        waiter(Duration.ofMinutes(1), throwing).await();

        assertThat(attempts).containsExactly(0L, 100L, 300L);
    }

    @Test
    void timeoutMessageCarriesTheLastError() {
        DependencyCheck throwing = new DependencyCheck() {

            @Override
            public String name() {
                return "broker";
            }

            @Override
            public DependencyStatus check() throws Exception {
                throw new java.net.ConnectException("Connection refused");
            }
        };

        assertThatExceptionOfType(DependencyTimeoutException.class)
                .isThrownBy(() -> waiter(Duration.ofSeconds(5), throwing).await())
                .withMessageContaining("'broker' (java.net.ConnectException: Connection refused)");
    }

    /** Virtual time: sleeping advances the clock instantly. */
    private static final class FakeTiming implements DependencyWaiter.Timing {

        private long nanos;

        @Override
        public long nanoTime() {
            return this.nanos;
        }

        @Override
        public void sleep(long nanos) {
            this.nanos += nanos;
        }

        long millis() {
            return TimeUnit.NANOSECONDS.toMillis(this.nanos);
        }
    }
}
