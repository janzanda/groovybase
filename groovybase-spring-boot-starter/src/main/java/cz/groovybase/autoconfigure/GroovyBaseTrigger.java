package cz.groovybase.autoconfigure;

import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationContextEvent;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.ResolvableType;

import cz.groovybase.Internal;
import cz.groovybase.runner.GroovyBaseRunner;
import cz.groovybase.runner.MigrationResult;
import cz.groovybase.targets.MigrationTargetProvider;

/**
 * Starts the run when the application is ready (or when the configured event arrives) and turns its
 * outcome into readiness, or into a process exit.
 *
 * <p>The run is started once per application context, whichever mode is active.
 */
@Internal
public class GroovyBaseTrigger implements GenericApplicationListener {

    private static final Logger log = LoggerFactory.getLogger(GroovyBaseTrigger.class);

    private final ObjectProvider<GroovyBaseRunner> runner;

    private final GroovyBaseMode mode;

    private final boolean blockReadiness;

    private final FailAction failAction;

    private final Class<?> triggerEventType;

    private final ReadinessGate readinessGate;

    private final ExitHandler exitHandler;

    private final ApplicationContext context;

    private final AtomicBoolean triggered = new AtomicBoolean();

    /**
     * @param runner looked up when the trigger event arrives, not when this listener is created: Spring
     *               creates listeners for the first event the application publishes, and the runner
     *               brings the data source and the transaction manager with it
     */
    public GroovyBaseTrigger(ObjectProvider<GroovyBaseRunner> runner, GroovyBaseProperties properties,
            Class<?> triggerEventType, ReadinessGate readinessGate, ExitHandler exitHandler,
            ApplicationContext context) {
        this.runner = runner;
        this.mode = properties.getMode();
        this.blockReadiness = properties.isBlockReadiness();
        this.failAction = properties.getFailAction();
        // A job always runs as soon as the application is up; a custom trigger only makes sense in 'auto'.
        this.triggerEventType = this.mode == GroovyBaseMode.RUN_ONCE ? ApplicationReadyEvent.class : triggerEventType;
        this.readinessGate = readinessGate;
        this.exitHandler = exitHandler;
        this.context = context;
    }

    @Override
    public boolean supportsEventType(ResolvableType eventType) {
        Class<?> type = eventType.toClass();
        if (PayloadApplicationEvent.class.isAssignableFrom(type)) {
            type = eventType.as(PayloadApplicationEvent.class).getGeneric().toClass();
        }
        return this.triggerEventType.isAssignableFrom(type);
    }

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        // Events of child contexts are also delivered to their parent; only our own context counts.
        if (event instanceof ApplicationReadyEvent ready && ready.getApplicationContext() != this.context) {
            return;
        }
        if (event instanceof ApplicationContextEvent contextEvent
                && contextEvent.getApplicationContext() != this.context) {
            return;
        }
        if (!this.triggered.compareAndSet(false, true)) {
            return;
        }
        GroovyBaseRunner runner = this.runner.getObject();
        requireRunnerOfTheTargets(runner);
        if (this.mode == GroovyBaseMode.RUN_ONCE) {
            runOnce(runner);
        }
        else if (this.blockReadiness) {
            runInApplication(runner);
        }
        else {
            Thread thread = new Thread(() -> runInApplication(runner), "groovybase-runner");
            thread.setDaemon(true);
            thread.start();
        }
    }

    /**
     * A {@link MigrationTargetProvider} bean is put to use by the runner groovybase creates. A runner the
     * application declares takes the place of that one. If it was created without the provider, it would
     * run the scripts once, wherever the data source of the application leads, and the targets would be
     * left out without a word.
     */
    private void requireRunnerOfTheTargets(GroovyBaseRunner runner) {
        if (runner.hasTargets()) {
            return;
        }
        String[] providers = beanNames(MigrationTargetProvider.class);
        if (providers.length > 0) {
            throw new IllegalStateException("The application has a MigrationTargetProvider bean ("
                    + String.join(", ", providers) + "), but the GroovyBaseRunner bean ("
                    + String.join(", ", beanNames(GroovyBaseRunner.class))
                    + ") was created without it, so the scripts would not be run on the targets. groovybase gives"
                    + " the provider to the runner it creates itself. Remove the GroovyBaseRunner bean of the"
                    + " application, or create it with the constructor that takes a MigrationTargetProvider.");
        }
    }

    /** Names of the beans of a type, in this context and in its parents. */
    private String[] beanNames(Class<?> type) {
        return BeanFactoryUtils.beanNamesForTypeIncludingAncestors(this.context, type, true, false);
    }

    private void runOnce(GroovyBaseRunner runner) {
        log.info("groovybase mode is run-once: running the scripts and exiting");
        MigrationResult result = runner.run();
        int exitCode = ExitCodes.of(result);
        log.info("groovybase run-once finished with exit code {}", exitCode);
        this.exitHandler.exit(exitCode);
    }

    private void runInApplication(GroovyBaseRunner runner) {
        MigrationResult result;
        try {
            result = runner.run();
        }
        catch (RuntimeException ex) {
            log.error("groovybase could not be started", ex);
            return;
        }
        if (!result.isFailed()) {
            this.readinessGate.open();
            return;
        }
        switch (this.failAction) {
            case EXIT -> {
                int exitCode = ExitCodes.of(result);
                log.error("groovybase failed, shutting the application down with exit code {}"
                        + " (groovybase.fail-action=exit)", exitCode);
                this.exitHandler.exit(exitCode);
            }
            case STAY_UNREADY -> {
                log.error("groovybase failed, the application keeps running but is NOT ready to accept traffic"
                        + " (groovybase.fail-action=stay-unready)");
                this.readinessGate.close();
            }
            case EXCEPTION -> {
                log.error("groovybase failed, throwing GroovyBaseFailedException (groovybase.fail-action=exception)");
                // Whoever survives the exception (a custom trigger event, a background run) is not ready.
                this.readinessGate.close();
                throw new GroovyBaseFailedException(result);
            }
            case ERROR -> {
                log.error("groovybase failed, throwing GroovyBaseFailedError (groovybase.fail-action=error)");
                this.readinessGate.close();
                throw new GroovyBaseFailedError(result);
            }
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
