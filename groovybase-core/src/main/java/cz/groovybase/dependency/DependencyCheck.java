package cz.groovybase.dependency;

/**
 * Tells whether something the scripts need (another service, a broker, ...) is ready.
 *
 * <p>Register implementations as beans; they are checked together with the dependencies declared in
 * the configuration. An implementation performs a single attempt and must return within a bounded
 * time: waiting and retrying is done by {@link DependencyWaiter}.
 */
public interface DependencyCheck {

    /** Name used in log messages. */
    String name();

    /**
     * Performs one attempt. Throwing an exception is treated the same as returning an unavailable
     * status.
     */
    DependencyStatus check() throws Exception;

    /** How long to pause between failed attempts. */
    default RetryPolicy retryPolicy() {
        return RetryPolicy.DEFAULT;
    }
}
