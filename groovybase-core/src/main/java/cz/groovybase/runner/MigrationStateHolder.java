package cz.groovybase.runner;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe holder of the {@link MigrationState}, written by the runner and read by whoever wants
 * to expose it (health indicator, readiness handling).
 *
 * <p>For a run over several targets ({@link cz.groovybase.targets.MigrationTargetProvider}),
 * {@link #get()} is the state of the run as a whole and {@link #targets()} has the state of each target.
 */
public class MigrationStateHolder {

    private final AtomicReference<MigrationState> state = new AtomicReference<>(MigrationState.pending());

    private final AtomicReference<Map<String, MigrationState>> targets = new AtomicReference<>(Map.of());

    public MigrationState get() {
        return this.state.get();
    }

    public void set(MigrationState state) {
        this.state.set(state);
    }

    /**
     * States of the targets of the current or last run by the name of the target, in the order in which
     * the targets are run. A target that has not been started is pending; after a run that stopped at a
     * failed target, the targets behind it stay that way. Empty for a run without targets.
     *
     * @return a snapshot that cannot be modified
     */
    public Map<String, MigrationState> targets() {
        return this.targets.get();
    }

    /** Replaces the states of all targets, at the start of a run. */
    public void setTargets(Map<String, MigrationState> targets) {
        this.targets.set(Collections.unmodifiableMap(new LinkedHashMap<>(targets)));
    }

    /** Sets the state of one target and leaves the others as they are. */
    public void setTarget(String target, MigrationState state) {
        this.targets.updateAndGet(current -> {
            Map<String, MigrationState> updated = new LinkedHashMap<>(current);
            updated.put(target, state);
            return Collections.unmodifiableMap(updated);
        });
    }
}
