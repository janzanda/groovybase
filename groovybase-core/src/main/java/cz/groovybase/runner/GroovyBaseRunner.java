package cz.groovybase.runner;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionOperations;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.dependency.DependencyTimeoutException;
import cz.groovybase.dependency.DependencyWaiter;
import cz.groovybase.engine.ScriptBindingsFactory;
import cz.groovybase.engine.ScriptExecutionException;
import cz.groovybase.engine.ScriptExecutor;
import cz.groovybase.lock.LockHandle;
import cz.groovybase.lock.LockTimeoutException;
import cz.groovybase.lock.MigrationLock;
import cz.groovybase.runner.MigrationResult.Outcome;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptCatalog;
import cz.groovybase.script.ScriptValidationException;

/**
 * Runs the scripts: waits for the dependencies, takes the cluster lock, decides what to execute,
 * executes it script by script and records every execution.
 *
 * <p>{@link #run()} does not throw for failures of the run itself; the outcome is in the returned
 * {@link MigrationResult} and in the {@link MigrationStateHolder}.
 */
public class GroovyBaseRunner {

    private static final Logger log = LoggerFactory.getLogger(GroovyBaseRunner.class);

    private final ScriptCatalog catalog;

    private final ChangelogRepository changelog;

    private final MigrationLock lock;

    private final DependencyWaiter dependencies;

    private final List<ScriptExecutor> executors;

    private final ScriptBindingsFactory bindingsFactory;

    private final TransactionOperations scriptTransactions;

    private final RunnerSettings settings;

    private final MigrationStateHolder stateHolder;

    private final AtomicBoolean running = new AtomicBoolean();

    /**
     * @param scriptTransactions transactions scripts run in. If the changelog
     *                           {@linkplain ChangelogRepository#joinsScriptTransaction() joins} them,
     *                           they must be backed by a transaction manager that manages the data
     *                           source the changelog is stored in, so that the record of a successful
     *                           script commits together with its work
     * @throws ScriptValidationException if no executor supports one of the scripts
     */
    public GroovyBaseRunner(ScriptCatalog catalog, ChangelogRepository changelog, MigrationLock lock,
            DependencyWaiter dependencies, List<ScriptExecutor> executors, ScriptBindingsFactory bindingsFactory,
            TransactionOperations scriptTransactions, RunnerSettings settings, MigrationStateHolder stateHolder) {
        this.catalog = catalog;
        this.changelog = changelog;
        this.lock = lock;
        this.dependencies = dependencies;
        this.executors = List.copyOf(executors);
        this.bindingsFactory = bindingsFactory;
        this.scriptTransactions = scriptTransactions;
        this.settings = settings;
        this.stateHolder = stateHolder;
        for (MigrationScript script : catalog.scripts()) {
            executorFor(script);
        }
    }

    /** The scripts this runner works with. */
    public ScriptCatalog catalog() {
        return this.catalog;
    }

    /** State of the current or last run. */
    public MigrationState state() {
        return this.stateHolder.get();
    }

    /**
     * Performs one run. Blocks until it is finished.
     *
     * @throws IllegalStateException if a run is already in progress in this instance
     */
    public MigrationResult run() {
        if (!this.running.compareAndSet(false, true)) {
            throw new IllegalStateException("A groovybase run is already in progress in this instance");
        }
        Instant startedAt = Instant.now();
        long started = System.nanoTime();
        List<String> executed = new ArrayList<>();
        try {
            Draft draft;
            try {
                draft = doRun(startedAt, executed);
            }
            catch (RuntimeException | Error ex) {
                log.error("groovybase run failed unexpectedly", ex);
                draft = Draft.failed(FailureKind.ERROR, null, describe(ex), ex);
            }
            // The lock is released by now; only then is the final state published.
            Duration duration = Duration.ofNanos(System.nanoTime() - started);
            MigrationResult result = new MigrationResult(draft.outcome, draft.failureKind, List.copyOf(executed),
                    draft.failedScript, draft.message, draft.error, duration);
            MigrationPhase phase = switch (draft.outcome) {
                case SUCCESS -> MigrationPhase.SUCCEEDED;
                case SKIPPED -> MigrationPhase.SKIPPED;
                case FAILED -> MigrationPhase.FAILED;
            };
            MigrationState previous = this.stateHolder.get();
            this.stateHolder.set(new MigrationState(phase, startedAt, Instant.now(), previous.planned(),
                    executed.size(), null, draft.failureKind, draft.failedScript, draft.message));
            logOutcome(result);
            return result;
        }
        finally {
            this.running.set(false);
        }
    }

    private Draft doRun(Instant startedAt, List<String> executed) {
        if (this.catalog.isEmpty()) {
            log.info("No scripts found, nothing to do");
            return Draft.success();
        }

        phase(MigrationPhase.WAITING_FOR_DEPENDENCIES, startedAt, 0, 0, null);
        try {
            this.dependencies.await();
        }
        catch (DependencyTimeoutException ex) {
            if (this.settings.dependencyTimeoutAction() == DependencyTimeoutAction.SKIP) {
                return Draft.skipped(ex.getMessage());
            }
            return Draft.failed(FailureKind.DEPENDENCY_TIMEOUT, null, ex.getMessage(), ex);
        }

        phase(MigrationPhase.WAITING_FOR_LOCK, startedAt, 0, 0, null);
        try (LockHandle handle = this.lock.acquire(this.settings.lockTimeout())) {
            phase(MigrationPhase.RUNNING, startedAt, 0, 0, null);
            this.changelog.ensureTable();
            MigrationPlan plan;
            try {
                plan = MigrationPlanner.plan(this.catalog.scripts(), this.changelog.findAll(),
                        this.settings.checksumMismatch());
            }
            catch (ChecksumMismatchException ex) {
                return Draft.failed(FailureKind.VALIDATION, null, ex.getMessage(), ex);
            }
            plan.warnings().forEach(log::warn);
            if (!plan.orphanedEntries().isEmpty()) {
                log.info("{} changelog entr{} no script any more: {}", plan.orphanedEntries().size(),
                        plan.orphanedEntries().size() == 1 ? "y has" : "ies have", plan.orphanedEntries());
            }
            int planned = plan.toRun().size();
            log.info("{} script(s) found, {} up to date, {} to execute", this.catalog.size(), plan.upToDate(),
                    planned);
            for (PlannedScript item : plan.toRun()) {
                MigrationScript script = item.script();
                if (!handle.isValid()) {
                    return Draft.failed(FailureKind.LOCK_LOST, null, "The lock was lost before " + script.fileName()
                            + " could be started; the remaining scripts were not executed", null);
                }
                phase(MigrationPhase.RUNNING, startedAt, planned, executed.size(), script.fileName());
                try {
                    execute(item, handle);
                }
                catch (LockLostDuringScript lost) {
                    if (lost.recorded) {
                        executed.add(script.fileName());
                    }
                    return Draft.failed(FailureKind.LOCK_LOST, null, lost.getMessage(), null);
                }
                catch (ScriptFailure failure) {
                    return Draft.failed(FailureKind.SCRIPT, script.fileName(),
                            "Script " + script.fileName() + " failed: " + describe(failure.getCause()),
                            failure.getCause());
                }
                executed.add(script.fileName());
            }
            phase(MigrationPhase.RUNNING, startedAt, planned, executed.size(), null);
            return Draft.success();
        }
        catch (LockTimeoutException ex) {
            return Draft.failed(FailureKind.LOCK_TIMEOUT, null, ex.getMessage(), ex);
        }
    }

    private void execute(PlannedScript item, LockHandle lock) {
        MigrationScript script = item.script();
        boolean transactional = script.transactional() != null ? script.transactional()
                : this.settings.transactional();
        // Whether there is a transaction to roll back; an application without a transaction manager has none.
        boolean undoable = transactional && this.scriptTransactions != TransactionOperations.withoutTransaction();
        ScriptExecutor executor = executorFor(script);
        Map<String, Object> bindings = this.bindingsFactory.create(script);
        Instant startedAt = Instant.now();
        long started = System.nanoTime();
        log.info("Executing {} ({}{})", script.fileName(), reason(item), transactional ? "" : ", no transaction");
        try {
            if (transactional && this.changelog.joinsScriptTransaction()) {
                // The record is written by the script's own transaction: both commit or neither does.
                this.scriptTransactions.executeWithoutResult(status -> {
                    invoke(executor, script, bindings);
                    if (undoable) {
                        requireLock(lock, script);
                    }
                    this.changelog.record(ChangelogEntry.success(script, startedAt, elapsedMillis(started),
                            this.settings.instanceId()));
                });
            }
            else {
                if (transactional) {
                    // The changelog is stored elsewhere: record the script once its transaction has committed.
                    this.scriptTransactions.executeWithoutResult(status -> {
                        invoke(executor, script, bindings);
                        if (undoable) {
                            requireLock(lock, script);
                        }
                    });
                }
                else {
                    invoke(executor, script, bindings);
                }
                this.changelog.recordInNewTransaction(ChangelogEntry.success(script, startedAt,
                        elapsedMillis(started), this.settings.instanceId()));
            }
            log.info("Executed {} in {} ms", script.fileName(), elapsedMillis(started));
        }
        catch (LockLostDuringScript lost) {
            // Not a failure of the script, and without the lock the changelog is not this instance's to write.
            throw lost;
        }
        catch (Throwable ex) {
            Throwable cause = ex instanceof ScriptExecutionException && ex.getCause() != null ? ex.getCause() : ex;
            long duration = elapsedMillis(started);
            log.error("Script {} failed after {} ms", script.fileName(), duration, cause);
            ChangelogEntry failure = ChangelogEntry.failure(script, startedAt, duration, describe(cause),
                    this.settings.instanceId());
            try {
                this.changelog.recordInNewTransaction(failure);
            }
            catch (RuntimeException refused) {
                recordWithShortMessage(failure, refused);
            }
            throw new ScriptFailure(cause);
        }
        if (!undoable && !lock.isValid()) {
            throw new LockLostDuringScript("The lock was lost while " + script.fileName() + " was running. It ran"
                    + " without a transaction, so what it did was kept and it is recorded as executed; the remaining"
                    + " scripts were not executed", true);
        }
    }

    /**
     * Called by a script's transaction when the script has finished, before anything is committed: once
     * the lock is lost, another instance may be running the same script.
     */
    private static void requireLock(LockHandle lock, MigrationScript script) {
        if (!lock.isValid()) {
            throw new LockLostDuringScript("The lock was lost while " + script.fileName() + " was running. Its"
                    + " transaction was rolled back and it is not recorded as executed; the remaining scripts were"
                    + " not executed", false);
        }
    }

    /**
     * Second attempt to record a failure the changelog did not accept. The error message is the one
     * value of a record whose size the failed script decides, so it is the one thing to make smaller.
     */
    private void recordWithShortMessage(ChangelogEntry failure, RuntimeException refused) {
        ChangelogEntry shortened = failure.withShortErrorMessage();
        if (shortened != failure) {
            try {
                this.changelog.recordInNewTransaction(shortened);
                log.warn("The changelog did not accept the record of the failure of {} with the whole error message"
                        + " ({}). It is recorded with the message cut to {} characters.", failure.fileName(),
                        refused.toString(), ChangelogEntry.SHORT_ERROR_LENGTH);
                return;
            }
            catch (RuntimeException refusedAgain) {
                refused.addSuppressed(refusedAgain);
            }
        }
        log.error("Could not record the failure of {} in the changelog", failure.fileName(), refused);
    }

    private static void invoke(ScriptExecutor executor, MigrationScript script, Map<String, Object> bindings) {
        try {
            executor.execute(script, bindings);
        }
        catch (RuntimeException ex) {
            throw ex;
        }
        catch (Exception ex) {
            throw new ScriptExecutionException("Script " + script.fileName() + " failed", ex);
        }
    }

    private ScriptExecutor executorFor(MigrationScript script) {
        for (ScriptExecutor executor : this.executors) {
            if (executor.supports(script)) {
                return executor;
            }
        }
        throw new ScriptValidationException("No script executor supports '." + script.extension() + "' files (script "
                + script.location() + ")");
    }

    private void phase(MigrationPhase phase, Instant startedAt, int planned, int executed, String currentScript) {
        this.stateHolder
                .set(new MigrationState(phase, startedAt, null, planned, executed, currentScript, null, null, null));
    }

    private void logOutcome(MigrationResult result) {
        long millis = result.duration().toMillis();
        switch (result.outcome()) {
            case SUCCESS -> log.info("groovybase finished successfully in {} ms, {} script(s) executed", millis,
                    result.executedScripts().size());
            case SKIPPED -> log.warn("groovybase executed nothing: {}. The scripts will be tried again on the next"
                    + " start.", result.message());
            case FAILED -> log.error("groovybase failed after {} ms ({}): {}", millis, result.failureKind(),
                    result.message());
        }
    }

    private static String reason(PlannedScript item) {
        return switch (item.reason()) {
            case NEW -> "new";
            case RETRY_AFTER_FAILURE -> "retry after a failed execution";
            case CHANGED -> "changed";
        };
    }

    private static long elapsedMillis(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    /** Exception class and message, followed by the root cause when it says something different. */
    static String describe(Throwable error) {
        String text = error.getClass().getName() + (error.getMessage() != null ? ": " + error.getMessage() : "");
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        if (root != error && root.getMessage() != null && !text.contains(root.getMessage())) {
            text += "; caused by " + root.getClass().getName() + ": " + root.getMessage();
        }
        return text;
    }

    private record Draft(Outcome outcome, FailureKind failureKind, String failedScript, String message,
            Throwable error) {

        static Draft success() {
            return new Draft(Outcome.SUCCESS, null, null, null, null);
        }

        static Draft skipped(String message) {
            return new Draft(Outcome.SKIPPED, null, null, message, null);
        }

        static Draft failed(FailureKind kind, String failedScript, String message, Throwable error) {
            return new Draft(Outcome.FAILED, kind, failedScript, message, error);
        }
    }

    /** The lock was lost while a script was running. It is not a failure of the script. */
    private static final class LockLostDuringScript extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** Whether the script ran without a transaction, so that its work was kept and recorded. */
        private final boolean recorded;

        LockLostDuringScript(String message, boolean recorded) {
            super(message);
            this.recorded = recorded;
        }
    }

    private static final class ScriptFailure extends RuntimeException {

        private static final long serialVersionUID = 1L;

        ScriptFailure(Throwable cause) {
            super(cause);
        }
    }
}
