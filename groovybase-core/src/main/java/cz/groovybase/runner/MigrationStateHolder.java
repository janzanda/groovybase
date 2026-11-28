package cz.groovybase.runner;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe holder of the {@link MigrationState}, written by the runner and read by whoever wants
 * to expose it (health indicator, readiness handling).
 */
public class MigrationStateHolder {

    private final AtomicReference<MigrationState> state = new AtomicReference<>(MigrationState.pending());

    public MigrationState get() {
        return this.state.get();
    }

    public void set(MigrationState state) {
        this.state.set(state);
    }
}
