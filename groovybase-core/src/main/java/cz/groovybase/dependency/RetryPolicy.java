package cz.groovybase.dependency;

import java.time.Duration;

/**
 * Exponential backoff between attempts of one dependency check.
 *
 * @param initialInterval pause after the first failed attempt
 * @param multiplier      factor applied to the pause after every further failed attempt (at least 1)
 * @param maxInterval     upper bound of the pause
 */
public record RetryPolicy(Duration initialInterval, double multiplier, Duration maxInterval) {

    /** 1 s, 2 s, 4 s, ... capped at 30 s. */
    public static final RetryPolicy DEFAULT = new RetryPolicy(Duration.ofSeconds(1), 2.0, Duration.ofSeconds(30));

    public RetryPolicy {
        if (initialInterval == null || initialInterval.isZero() || initialInterval.isNegative()) {
            throw new IllegalArgumentException("Retry initial interval must be positive");
        }
        if (multiplier < 1.0 || Double.isNaN(multiplier) || Double.isInfinite(multiplier)) {
            throw new IllegalArgumentException("Retry multiplier must be at least 1");
        }
        if (maxInterval == null || maxInterval.compareTo(initialInterval) < 0) {
            throw new IllegalArgumentException("Retry max interval must not be shorter than the initial interval");
        }
    }

    /**
     * Pause after the given failed attempt.
     *
     * @param failedAttempts number of failed attempts so far, starting at 1
     */
    public Duration delayAfter(int failedAttempts) {
        double millis = this.initialInterval.toMillis() * Math.pow(this.multiplier, Math.max(0, failedAttempts - 1));
        if (millis >= this.maxInterval.toMillis()) {
            return this.maxInterval;
        }
        return Duration.ofMillis(Math.max(1, (long) millis));
    }
}
