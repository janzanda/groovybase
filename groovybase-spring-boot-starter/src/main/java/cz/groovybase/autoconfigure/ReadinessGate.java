package cz.groovybase.autoconfigure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;

import cz.groovybase.Internal;

/**
 * Keeps the readiness state at {@link ReadinessState#REFUSING_TRAFFIC} while the gate is closed.
 *
 * <p>Spring Boot itself publishes {@link ReadinessState#ACCEPTING_TRAFFIC} right after
 * {@code ApplicationReadyEvent}. While the gate is closed (scripts have not finished, or they failed
 * and the application is configured to stay unready), every such event is answered with
 * {@code REFUSING_TRAFFIC}. Opening the gate publishes {@code ACCEPTING_TRAFFIC} if one was held back.
 *
 * <p>The gate has to be notified after the {@link ApplicationAvailability} bean has recorded the
 * event, otherwise that bean would record Spring Boot's event last. Both listeners have the lowest
 * precedence and this bean is created after {@link ApplicationAvailability} because it depends on it;
 * {@code ReadinessIntegrationTest} verifies the resulting state through a real application start.
 */
@Internal
public class ReadinessGate implements ApplicationListener<AvailabilityChangeEvent<?>>, Ordered {

    private static final Logger log = LoggerFactory.getLogger(ReadinessGate.class);

    private final ApplicationContext context;

    private final ApplicationAvailability availability;

    private volatile boolean closed;

    private volatile boolean heldBack;

    /**
     * @param availability the availability bean, {@code null} if the application has none
     * @param closed       whether the gate starts closed
     */
    public ReadinessGate(ApplicationContext context, ApplicationAvailability availability, boolean closed) {
        this.context = context;
        this.availability = availability;
        this.closed = closed;
    }

    public boolean isClosed() {
        return this.closed;
    }

    /** Lets the application become ready; publishes the readiness that was held back, if any. */
    public void open() {
        this.closed = false;
        if (this.heldBack) {
            this.heldBack = false;
            log.debug("Readiness gate opened, publishing ACCEPTING_TRAFFIC");
            AvailabilityChangeEvent.publish(this.context, ReadinessState.ACCEPTING_TRAFFIC);
        }
    }

    /** Makes (or keeps) the application not ready. */
    public void close() {
        this.closed = true;
        if (this.availability != null
                && this.availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC) {
            this.heldBack = true;
            AvailabilityChangeEvent.publish(this.context, ReadinessState.REFUSING_TRAFFIC);
        }
    }

    @Override
    public void onApplicationEvent(AvailabilityChangeEvent<?> event) {
        if (this.closed && event.getState() == ReadinessState.ACCEPTING_TRAFFIC) {
            this.heldBack = true;
            log.debug("Readiness gate is closed, answering ACCEPTING_TRAFFIC with REFUSING_TRAFFIC");
            AvailabilityChangeEvent.publish(this.context, ReadinessState.REFUSING_TRAFFIC);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
