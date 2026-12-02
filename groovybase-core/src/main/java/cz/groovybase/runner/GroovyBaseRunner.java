package cz.groovybase.runner;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.changelog.ExecutionStatus;
import cz.groovybase.changelog.JdbcChangelogRepository;
import cz.groovybase.dependency.DependencyTimeoutException;
import cz.groovybase.dependency.DependencyWaiter;
import cz.groovybase.engine.ScriptBindingsFactory;
import cz.groovybase.engine.ScriptExecutionException;
import cz.groovybase.engine.ScriptExecutor;
import cz.groovybase.lock.JdbcMigrationLock;
import cz.groovybase.lock.LockHandle;
import cz.groovybase.lock.LockLostException;
import cz.groovybase.lock.LockTimeoutException;
import cz.groovybase.lock.MigrationLock;
import cz.groovybase.lock.ScriptLock;
import cz.groovybase.runner.MigrationResult.Outcome;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptCatalog;
import cz.groovybase.script.ScriptValidationException;
import cz.groovybase.targets.MigrationTarget;
import cz.groovybase.targets.MigrationTargetProvider;
import cz.groovybase.targets.TargetFailureAction;
import cz.groovybase.targets.TargetSettings;

/**
 * Runs the scripts: waits for the dependencies, takes the cluster lock, decides what to execute,
 * executes it script by script and records every execution.
 *
 * <p>{@link #run()} does not throw for failures of the run itself; the outcome is in the returned
 * {@link MigrationResult} and in the {@link MigrationStateHolder}.
 *
 * <p>A runner created with a {@link MigrationTargetProvider} does the part after the dependencies once
 * for every target, each with a lock and a changelog of its own, see {@link MigrationTarget}.
 */
public class GroovyBaseRunner {

    private static final Logger log = LoggerFactory.getLogger(GroovyBaseRunner.class);

    private final ScriptCatalog catalog;

    /** The changelog of a run without targets, otherwise {@code null}. */
    private final ChangelogRepository changelog;

    /** The lock of a run without targets, otherwise {@code null}. */
    private final MigrationLock lock;

    /** Who lists the targets, {@code null} for a run without targets. */
    private final MigrationTargetProvider targetProvider;

    private final TargetSettings targetSettings;

    /** The data source the transactions of the scripts run on, if records of targets are written through it. */
    private final DataSource scriptDataSource;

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
     *                           script commits together with its work. For an application that has no
     *                           transaction manager it is
     *                           {@link TransactionOperations#withoutTransaction()}: a script that does
     *                           not ask for a transaction itself then runs without one, whatever
     *                           {@link RunnerSettings#transactional()} says
     * @throws ScriptValidationException if no executor supports one of the scripts
     */
    public GroovyBaseRunner(ScriptCatalog catalog, ChangelogRepository changelog, MigrationLock lock,
            DependencyWaiter dependencies, List<ScriptExecutor> executors, ScriptBindingsFactory bindingsFactory,
            TransactionOperations scriptTransactions, RunnerSettings settings, MigrationStateHolder stateHolder) {
        this(catalog, changelog, lock, null, null, null, dependencies, executors, bindingsFactory,
                scriptTransactions, settings, stateHolder);
    }

    /**
     * A runner that runs the scripts once for every target of the provider. The changelog and the lock
     * of a target are two tables in the database of the target, reached through
     * {@link MigrationTarget#dataSource()}.
     *
     * @param targets            lists the targets, once per run
     * @param targetSettings     table names, time-to-live of the locks and what to do when a target fails
     * @param scriptDataSource   the data source the transactions of {@code scriptTransactions} run on: the
     *                           one of the application, which {@link MigrationTarget#inContext(Runnable)}
     *                           makes lead to the target. The record of a successful script is written
     *                           through it by the transaction of the script, so both commit or neither
     *                           does; afterwards the runner reads the record through the data source of
     *                           the target, and a target that does not have it has failed. {@code null}
     *                           if there is no such data source: a record is then written through the data
     *                           source of the target once the transaction of the script has committed
     * @param scriptTransactions transactions scripts run in, see the other constructor
     * @throws ScriptValidationException if no executor supports one of the scripts
     */
    public GroovyBaseRunner(ScriptCatalog catalog, MigrationTargetProvider targets, TargetSettings targetSettings,
            DataSource scriptDataSource, DependencyWaiter dependencies, List<ScriptExecutor> executors,
            ScriptBindingsFactory bindingsFactory, TransactionOperations scriptTransactions, RunnerSettings settings,
            MigrationStateHolder stateHolder) {
        this(catalog, null, null, requireNonNull(targets, "targets"), requireNonNull(targetSettings, "targetSettings"),
                scriptDataSource, dependencies, executors, bindingsFactory, scriptTransactions, settings, stateHolder);
    }

    private GroovyBaseRunner(ScriptCatalog catalog, ChangelogRepository changelog, MigrationLock lock,
            MigrationTargetProvider targetProvider, TargetSettings targetSettings, DataSource scriptDataSource,
            DependencyWaiter dependencies, List<ScriptExecutor> executors, ScriptBindingsFactory bindingsFactory,
            TransactionOperations scriptTransactions, RunnerSettings settings, MigrationStateHolder stateHolder) {
        this.catalog = catalog;
        this.changelog = changelog;
        this.lock = lock;
        this.targetProvider = targetProvider;
        this.targetSettings = targetSettings;
        this.scriptDataSource = scriptDataSource;
        this.dependencies = dependencies;
        this.executors = List.copyOf(executors);
        this.bindingsFactory = bindingsFactory;
        this.scriptTransactions = scriptTransactions;
        this.settings = settings;
        this.stateHolder = stateHolder;
        requireExecutors(catalog, this.executors);
    }

    private static <T> T requireNonNull(T value, String name) {
        if (value == null) {
            throw new IllegalArgumentException("A runner over targets needs " + name);
        }
        return value;
    }

    /**
     * Checks that every script can be run. The runner does it when it is created; whoever creates the
     * runner late can call this earlier, to refuse such a script while the application is starting.
     *
     * @throws ScriptValidationException if no executor supports one of the scripts
     */
    public static void requireExecutors(ScriptCatalog catalog, List<ScriptExecutor> executors) {
        for (MigrationScript script : catalog.scripts()) {
            executorFor(script, executors);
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
     * Whether this runner was created with a {@link MigrationTargetProvider}, so that it runs the scripts
     * once for every target the provider lists.
     */
    public boolean hasTargets() {
        return this.targetProvider != null;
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
                    draft.failedScript, draft.message, draft.error, duration, draft.targets);
            MigrationPhase phase = finalPhase(draft.outcome);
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
        if (this.targetProvider != null) {
            // What the previous run of this instance left behind is not the state of this one.
            this.stateHolder.setTargets(Map.of());
        }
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

        if (this.targetProvider != null) {
            return runTargets(startedAt, executed);
        }
        return runScripts(new Store(this.changelog, this.lock, null, null),
                (phase, planned, done, currentScript) -> phase(phase, startedAt, planned, done, currentScript),
                executed);
    }

    /**
     * Takes the lock of the store and brings its changelog up to date with the scripts.
     *
     * @param executed receives the file name of every script executed and recorded
     */
    private Draft runScripts(Store store, Progress progress, List<String> executed) {
        progress.phase(MigrationPhase.WAITING_FOR_LOCK, 0, 0, null);
        try (LockHandle handle = store.lock().acquire(this.settings.lockTimeout())) {
            progress.phase(MigrationPhase.RUNNING, 0, 0, null);
            store.changelog().ensureTable();
            MigrationPlan plan;
            try {
                plan = MigrationPlanner.plan(this.catalog.scripts(), store.changelog().findAll(),
                        this.settings.checksumMismatch());
            }
            catch (ChecksumMismatchException ex) {
                return Draft.failed(FailureKind.VALIDATION, null, ex.getMessage(), ex);
            }
            plan.warnings().forEach(log::warn);
            if (!plan.orphanedEntries().isEmpty()) {
                orphanedEntries(store.changelog(), plan.orphanedEntries());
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
                progress.phase(MigrationPhase.RUNNING, planned, executed.size(), script.fileName());
                try {
                    execute(item, handle, store);
                }
                catch (LockLostDuringScript lost) {
                    if (lost.recorded) {
                        executed.add(script.fileName());
                    }
                    return Draft.failed(FailureKind.LOCK_LOST, null, lost.getMessage(), null);
                }
                catch (RecordNotInTarget missing) {
                    return Draft.failed(FailureKind.ERROR, null, missing.getMessage(), null);
                }
                catch (ScriptFailure failure) {
                    return Draft.failed(FailureKind.SCRIPT, script.fileName(),
                            "Script " + script.fileName() + " failed: " + describe(failure.getCause()),
                            failure.getCause());
                }
                executed.add(script.fileName());
            }
            progress.phase(MigrationPhase.RUNNING, planned, executed.size(), null);
            return Draft.success();
        }
        catch (LockTimeoutException ex) {
            return Draft.failed(FailureKind.LOCK_TIMEOUT, null, ex.getMessage(), ex);
        }
    }

    /**
     * The run over the targets of the provider, one after another.
     *
     * @param executed receives every script executed and recorded, as {@code "target: file name"}
     */
    private Draft runTargets(Instant startedAt, List<String> executed) {
        List<MigrationTarget> targets = validTargets(this.targetProvider.targets());
        if (targets.isEmpty()) {
            log.warn("The MigrationTargetProvider listed no targets, so there is nothing to run the scripts on."
                    + " No script was executed.");
            return Draft.success();
        }
        Map<String, MigrationState> pending = new LinkedHashMap<>();
        targets.forEach(target -> pending.put(target.name(), MigrationState.pending()));
        this.stateHolder.setTargets(pending);
        log.info("Running the scripts on {} target(s): {}", targets.size(), pending.keySet());

        List<TargetResult> results = new ArrayList<>();
        List<TargetResult> failed = new ArrayList<>();
        List<String> notRun = new ArrayList<>();
        int planned = 0;
        for (int index = 0; index < targets.size(); index++) {
            MigrationTarget target = targets.get(index);
            if (!failed.isEmpty() && this.targetSettings.onFailure() == TargetFailureAction.STOP) {
                notRun.add(target.name());
                continue;
            }
            TargetProgress progress = new TargetProgress(target.name(), startedAt, planned, executed.size());
            TargetResult result = runTarget(target, index + 1, targets.size(), progress);
            planned += progress.planned;
            results.add(result);
            result.result().executedScripts().forEach(script -> executed.add(scriptOf(target.name(), script)));
            if (result.result().isFailed()) {
                failed.add(result);
            }
        }
        if (failed.isEmpty()) {
            return new Draft(Outcome.SUCCESS, null, null, null, null, List.copyOf(results));
        }
        if (!notRun.isEmpty()) {
            log.error("The scripts were not run on {} target(s) behind the one that failed: {}", notRun.size(),
                    notRun);
        }
        TargetResult first = failed.get(0);
        return new Draft(Outcome.FAILED, first.result().failureKind(),
                first.result().failedScript() != null ? scriptOf(first.target(), first.result().failedScript()) : null,
                describe(failed, targets.size(), notRun), first.result().error(), List.copyOf(results));
    }

    /** The targets of the provider, refused if the runner could not tell them apart. */
    private static List<MigrationTarget> validTargets(List<MigrationTarget> targets) {
        if (targets == null) {
            throw new IllegalStateException("The MigrationTargetProvider returned null instead of a list of targets");
        }
        Set<String> names = new HashSet<>();
        for (MigrationTarget target : targets) {
            if (target == null) {
                throw new IllegalStateException("The MigrationTargetProvider returned a list with a null in it");
            }
            String name = target.name();
            if (name == null || name.isBlank()) {
                throw new IllegalStateException("The MigrationTargetProvider returned a target without a name");
            }
            if (!names.add(name)) {
                throw new IllegalStateException("The MigrationTargetProvider returned two targets named '" + name
                        + "'; the name of a target must be unique");
            }
        }
        return List.copyOf(targets);
    }

    private TargetResult runTarget(MigrationTarget target, int position, int count, TargetProgress progress) {
        String name = target.name();
        Instant startedAt = Instant.now();
        long started = System.nanoTime();
        List<String> executed = new ArrayList<>();
        progress.startedAt = startedAt;
        String outerTarget = MDC.get(MigrationTarget.MDC_KEY);
        MDC.put(MigrationTarget.MDC_KEY, name);
        try {
            log.info("Target '{}' ({} of {})", name, position, count);
            Draft draft = inContext(target, () -> runScripts(storeOf(target), progress, executed));
            MigrationResult result = new MigrationResult(draft.outcome, draft.failureKind, List.copyOf(executed),
                    draft.failedScript, draft.message, draft.error, Duration.ofNanos(System.nanoTime() - started));
            this.stateHolder.setTarget(name, new MigrationState(finalPhase(draft.outcome), startedAt, Instant.now(),
                    progress.planned, executed.size(), null, draft.failureKind, draft.failedScript, draft.message));
            if (result.isFailed()) {
                log.error("Target '{}' failed after {} ms ({}): {}", name, result.duration().toMillis(),
                        result.failureKind(), result.message());
            }
            else {
                log.info("Target '{}' finished successfully in {} ms, {} script(s) executed", name,
                        result.duration().toMillis(), executed.size());
            }
            return new TargetResult(name, result);
        }
        finally {
            if (outerTarget != null) {
                MDC.put(MigrationTarget.MDC_KEY, outerTarget);
            }
            else {
                MDC.remove(MigrationTarget.MDC_KEY);
            }
        }
    }

    /**
     * Has the target run the work and makes sure it did so the way {@link MigrationTarget#inContext} asks
     * for: once, before it returned.
     */
    private static Draft inContext(MigrationTarget target, Supplier<Draft> work) {
        String name = target.name();
        AtomicBoolean entered = new AtomicBoolean();
        AtomicBoolean returned = new AtomicBoolean();
        AtomicBoolean misused = new AtomicBoolean();
        AtomicReference<Draft> outcome = new AtomicReference<>();
        try {
            target.inContext(() -> {
                if (returned.get() || !entered.compareAndSet(false, true)) {
                    misused.set(true);
                    throw new IllegalStateException("MigrationTarget.inContext of target '" + name
                            + "' must run the work it is given exactly once, before it returns");
                }
                Draft draft;
                try {
                    draft = work.get();
                }
                catch (RuntimeException | Error ex) {
                    log.error("The run on target '{}' failed unexpectedly", name, ex);
                    draft = Draft.failed(FailureKind.ERROR, null, describe(ex), ex);
                }
                outcome.set(draft);
            });
        }
        catch (RuntimeException | Error ex) {
            returned.set(true);
            Draft draft = outcome.get();
            if (draft != null && draft.outcome == Outcome.FAILED) {
                // The target has failed already; what went wrong around it afterwards does not replace that.
                log.warn("MigrationTarget.inContext of target '{}' failed as well, after the run it wrapped", name, ex);
                return draft;
            }
            log.error("MigrationTarget.inContext of target '{}' failed", name, ex);
            return Draft.failed(FailureKind.ERROR, null, "MigrationTarget.inContext of target '" + name + "' failed "
                    + (draft != null ? "after the scripts had been run" : "before any script was run") + ": "
                    + describe(ex), ex);
        }
        returned.set(true);
        Draft draft = outcome.get();
        if (draft == null) {
            return Draft.failed(FailureKind.ERROR, null, "MigrationTarget.inContext of target '" + name
                    + "' returned without running the work it was given, so no script was run", null);
        }
        if (misused.get() && draft.outcome != Outcome.FAILED) {
            return Draft.failed(FailureKind.ERROR, null, "MigrationTarget.inContext of target '" + name
                    + "' ran the work it was given more than once. The scripts were run the first time only.", null);
        }
        return draft;
    }

    /** The changelog and the lock of a target: two tables in its database. */
    private Store storeOf(MigrationTarget target) {
        DataSource dataSource = target.dataSource();
        if (dataSource == null) {
            throw new IllegalStateException("Target '" + target.name() + "' has no DataSource");
        }
        JdbcChangelogRepository own = new JdbcChangelogRepository(dataSource, this.targetSettings.changelogTable());
        JdbcChangelogRepository joining = this.scriptDataSource == null ? null
                : new JdbcChangelogRepository(new JdbcTemplate(this.scriptDataSource),
                        TransactionOperations.withoutTransaction(), this.targetSettings.changelogTable());
        return new Store(new TargetChangelog(own, joining), new JdbcMigrationLock(dataSource,
                this.targetSettings.lockTable(), this.settings.instanceId(), this.targetSettings.lockTtl()), target,
                own);
    }

    private static String scriptOf(String target, String script) {
        return target + ": " + script;
    }

    /** Message of a run in which targets failed. */
    private static String describe(List<TargetResult> failed, int count, List<String> notRun) {
        TargetResult first = failed.get(0);
        StringBuilder message = new StringBuilder();
        if (failed.size() == 1) {
            message.append("Target '").append(first.target()).append("' failed: ").append(first.result().message());
        }
        else {
            message.append(failed.size()).append(" of ").append(count).append(" targets failed (")
                    .append(String.join(", ", failed.stream().map(TargetResult::target).toList()))
                    .append("). The first of them, '").append(first.target()).append("': ")
                    .append(first.result().message());
        }
        if (!notRun.isEmpty()) {
            message.append(". The scripts were not run on the targets behind it: ").append(String.join(", ", notRun));
        }
        return message.toString();
    }

    /** Entries of the changelog whose script is not among the scripts any more. Called while the lock is held. */
    private void orphanedEntries(ChangelogRepository changelog, List<String> scriptIds) {
        boolean one = scriptIds.size() == 1;
        if (this.settings.orphanedEntries() == OrphanedEntriesAction.DELETE) {
            try {
                changelog.delete(scriptIds);
                log.info("Deleted {} changelog entr{} no script any more: {}", scriptIds.size(),
                        one ? "y that had" : "ies that had", scriptIds);
                return;
            }
            catch (UnsupportedOperationException ex) {
                log.warn("Changelog entries without a script were to be deleted, but they stay: {}", ex.getMessage());
            }
        }
        log.info("{} changelog entr{} no script any more: {}. {} in the changelog and {} reported at every start;"
                + " groovybase.orphaned-entries=delete removes {}.", scriptIds.size(), one ? "y has" : "ies have",
                scriptIds, one ? "It stays" : "They stay", one ? "is" : "are", one ? "it" : "them");
    }

    private void execute(PlannedScript item, LockHandle lock, Store store) {
        MigrationScript script = item.script();
        ChangelogRepository changelog = store.changelog();
        // Whether there are transactions to run a script in; an application without a transaction manager has none.
        boolean transactions = this.scriptTransactions != TransactionOperations.withoutTransaction();
        boolean transactional = script.transactional() != null ? script.transactional()
                : this.settings.transactional() && transactions;
        // Whether there is a transaction to roll back.
        boolean undoable = transactional && transactions;
        ScriptExecutor executor = executorFor(script, this.executors);
        Map<String, Object> bindings = new LinkedHashMap<>(this.bindingsFactory.create(script));
        // A variable of that name that the application defines itself stays the application's.
        bindings.putIfAbsent(ScriptLock.VARIABLE, scriptLock(lock, script));
        if (store.target() != null) {
            bindings.putIfAbsent(MigrationTarget.VARIABLE, store.target());
        }
        Instant startedAt = Instant.now();
        long started = System.nanoTime();
        // Whether the record is written by the transaction of the script.
        boolean joined = transactional && changelog.joinsScriptTransaction();
        log.info("Executing {} ({}{})", script.fileName(), reason(item), transactional ? "" : ", no transaction");
        try {
            if (joined) {
                // The record is written by the script's own transaction: both commit or neither does.
                this.scriptTransactions.executeWithoutResult(status -> {
                    invoke(executor, script, bindings);
                    if (undoable) {
                        requireLock(lock, script);
                    }
                    changelog.record(ChangelogEntry.success(script, startedAt, elapsedMillis(started),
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
                changelog.recordInNewTransaction(ChangelogEntry.success(script, startedAt,
                        elapsedMillis(started), this.settings.instanceId()));
            }
            log.info("Executed {} in {} ms", script.fileName(), elapsedMillis(started));
        }
        catch (LockLostDuringScript lost) {
            // Not a failure of the script, and without the lock the changelog is not this instance's to write.
            throw lost;
        }
        catch (Throwable ex) {
            if (stoppedBecauseTheLockIsLost(ex)) {
                // The script found out itself and stopped. Its own transactions are rolled back by now.
                throw new LockLostDuringScript("The lock was lost while " + script.fileName() + " was running, and"
                        + " the script stopped. " + (undoable ? "Its transaction was rolled back and it"
                                : "It ran without a transaction, so what it had committed by then was kept; it")
                        + " is not recorded as executed; the remaining scripts were not executed", false);
            }
            Throwable cause = ex instanceof ScriptExecutionException && ex.getCause() != null ? ex.getCause() : ex;
            long duration = elapsedMillis(started);
            log.error("Script {} failed after {} ms", script.fileName(), duration, cause);
            ChangelogEntry failure = ChangelogEntry.failure(script, startedAt, duration, describe(cause),
                    this.settings.instanceId());
            try {
                changelog.recordInNewTransaction(failure);
            }
            catch (RuntimeException refused) {
                recordWithShortMessage(changelog, failure, refused);
            }
            throw new ScriptFailure(cause);
        }
        if (joined && store.ownChangelog() != null) {
            requireRecordInTarget(store, script);
        }
        if (!undoable && !lock.isValid()) {
            throw new LockLostDuringScript("The lock was lost while " + script.fileName() + " was running. It ran"
                    + " without a transaction, so what it did was kept and it is recorded as executed; the remaining"
                    + " scripts were not executed", true);
        }
    }

    /**
     * The transaction of the script wrote the record through the data source of the application. Whether
     * that led to the target is up to {@link MigrationTarget#inContext}, so the record is looked up where
     * it belongs. While the lock is held, a script that was to be executed has such a record only if this
     * execution left it there.
     */
    private static void requireRecordInTarget(Store store, MigrationScript script) {
        Optional<ChangelogEntry> entry = store.ownChangelog().find(script.id());
        if (entry.isEmpty() || entry.get().status() != ExecutionStatus.SUCCESS
                || !entry.get().checksum().equals(script.checksum())) {
            throw new RecordNotInTarget("The transaction of " + script.fileName() + " was committed, but its record"
                    + " is not in the changelog of target '" + store.target().name() + "'. The script did not run on"
                    + " the database of the target: what it changed, and its record, went wherever the DataSource"
                    + " of the application led at that moment. MigrationTarget.inContext has to make that data"
                    + " source lead to the target. The remaining scripts were not executed");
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

    /** The lock as the script sees it: something to ask, nothing to release. */
    private static ScriptLock scriptLock(LockHandle lock, MigrationScript script) {
        return new ScriptLock() {

            @Override
            public boolean isValid() {
                return lock.isValid();
            }

            @Override
            public void ensureHeld() {
                if (!lock.isValid()) {
                    throw new LockLostException("The lock was lost while " + script.fileName() + " was running");
                }
            }

            @Override
            public String toString() {
                return "lock of the run (" + (lock.isValid() ? "held" : "lost") + ")";
            }
        };
    }

    /** Whether the script ended with what {@link ScriptLock#ensureHeld()} throws, wrapped or not. */
    private static boolean stoppedBecauseTheLockIsLost(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 50; depth++) {
            if (current instanceof LockLostException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * Second attempt to record a failure the changelog did not accept. The error message is the one
     * value of a record whose size the failed script decides, so it is the one thing to make smaller.
     */
    private void recordWithShortMessage(ChangelogRepository changelog, ChangelogEntry failure,
            RuntimeException refused) {
        ChangelogEntry shortened = failure.withShortErrorMessage();
        if (shortened != failure) {
            try {
                changelog.recordInNewTransaction(shortened);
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

    private static ScriptExecutor executorFor(MigrationScript script, List<ScriptExecutor> executors) {
        for (ScriptExecutor executor : executors) {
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

    private static MigrationPhase finalPhase(Outcome outcome) {
        return switch (outcome) {
            case SUCCESS -> MigrationPhase.SUCCEEDED;
            case SKIPPED -> MigrationPhase.SKIPPED;
            case FAILED -> MigrationPhase.FAILED;
        };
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
            Throwable error, List<TargetResult> targets) {

        static Draft success() {
            return new Draft(Outcome.SUCCESS, null, null, null, null, List.of());
        }

        static Draft skipped(String message) {
            return new Draft(Outcome.SKIPPED, null, null, message, null, List.of());
        }

        static Draft failed(FailureKind kind, String failedScript, String message, Throwable error) {
            return new Draft(Outcome.FAILED, kind, failedScript, message, error, List.of());
        }
    }

    /**
     * What one pass over the scripts works with.
     *
     * @param target       the target of the pass, {@code null} for a run without targets
     * @param ownChangelog the changelog as the data source of the target shows it, {@code null} for a run
     *                     without targets
     */
    private record Store(ChangelogRepository changelog, MigrationLock lock, MigrationTarget target,
            JdbcChangelogRepository ownChangelog) {
    }

    /** Where a pass over the scripts says how far it is. */
    @FunctionalInterface
    private interface Progress {

        void phase(MigrationPhase phase, int planned, int executed, String currentScript);
    }

    /** Progress of one target: its own state, and the state of the run with the targets before it added. */
    private final class TargetProgress implements Progress {

        private final String name;

        private final Instant runStartedAt;

        private final int plannedBefore;

        private final int executedBefore;

        private Instant startedAt;

        private int planned;

        TargetProgress(String name, Instant runStartedAt, int plannedBefore, int executedBefore) {
            this.name = name;
            this.runStartedAt = runStartedAt;
            this.plannedBefore = plannedBefore;
            this.executedBefore = executedBefore;
        }

        @Override
        public void phase(MigrationPhase phase, int planned, int executed, String currentScript) {
            this.planned = planned;
            GroovyBaseRunner.this.stateHolder.setTarget(this.name, new MigrationState(phase, this.startedAt, null,
                    planned, executed, currentScript, null, null, null));
            GroovyBaseRunner.this.phase(phase, this.runStartedAt, this.plannedBefore + planned,
                    this.executedBefore + executed, currentScript != null ? scriptOf(this.name, currentScript) : null);
        }
    }

    /**
     * The changelog of a target. Everything goes through the data source of the target, except the record
     * the transaction of a script writes: that goes through the data source the transaction runs on.
     */
    private static final class TargetChangelog implements ChangelogRepository {

        private final JdbcChangelogRepository own;

        private final JdbcChangelogRepository joining;

        TargetChangelog(JdbcChangelogRepository own, JdbcChangelogRepository joining) {
            this.own = own;
            this.joining = joining;
        }

        @Override
        public void ensureTable() {
            this.own.ensureTable();
        }

        @Override
        public Map<String, ChangelogEntry> findAll() {
            return this.own.findAll();
        }

        @Override
        public boolean joinsScriptTransaction() {
            return this.joining != null;
        }

        @Override
        public void record(ChangelogEntry entry) {
            this.joining.record(entry);
        }

        @Override
        public void recordInNewTransaction(ChangelogEntry entry) {
            this.own.recordInNewTransaction(entry);
        }

        @Override
        public void delete(Collection<String> scriptIds) {
            this.own.delete(scriptIds);
        }
    }

    /** A script was committed, and its record is not where the changelog of its target is read. */
    private static final class RecordNotInTarget extends RuntimeException {

        private static final long serialVersionUID = 1L;

        RecordNotInTarget(String message) {
            super(message);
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
