package cz.groovybase.autoconfigure;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

import cz.groovybase.runner.MigrationState;
import cz.groovybase.runner.MigrationStateHolder;

/**
 * Health of the scripts of this instance: {@code running}, {@code ok} or {@code failed}
 * (plus {@code pending} before the run starts and {@code skipped} when the dependencies were not
 * available and the run was skipped).
 *
 * <ul>
 * <li>ok, skipped: {@code UP}</li>
 * <li>failed: {@code DOWN}</li>
 * <li>pending, running: {@code OUT_OF_SERVICE} when readiness is blocked until the scripts finish,
 * otherwise {@code UP}</li>
 * </ul>
 */
public class GroovyBaseHealthIndicator implements HealthIndicator {

    private final MigrationStateHolder stateHolder;

    private final boolean blockReadiness;

    public GroovyBaseHealthIndicator(MigrationStateHolder stateHolder, boolean blockReadiness) {
        this.stateHolder = stateHolder;
        this.blockReadiness = blockReadiness;
    }

    @Override
    public Health health() {
        MigrationState state = this.stateHolder.get();
        Health.Builder builder;
        String summary;
        switch (state.phase()) {
            case SUCCEEDED -> {
                builder = Health.up();
                summary = "ok";
            }
            case SKIPPED -> {
                builder = Health.up();
                summary = "skipped";
            }
            case FAILED -> {
                builder = Health.down();
                summary = "failed";
            }
            case PENDING -> {
                builder = this.blockReadiness ? Health.outOfService() : Health.up();
                summary = "pending";
            }
            default -> {
                builder = this.blockReadiness ? Health.outOfService() : Health.up();
                summary = "running";
            }
        }
        builder.withDetail("state", summary).withDetail("phase", state.phase().name());
        if (state.startedAt() != null) {
            builder.withDetail("startedAt", state.startedAt().toString());
        }
        if (state.finishedAt() != null) {
            builder.withDetail("finishedAt", state.finishedAt().toString());
        }
        if (state.phase().isActive() || state.phase().isFinished()) {
            builder.withDetail("executedScripts", state.executed());
            builder.withDetail("plannedScripts", state.planned());
        }
        if (state.currentScript() != null) {
            builder.withDetail("currentScript", state.currentScript());
        }
        if (state.failureKind() != null) {
            builder.withDetail("failure", state.failureKind().name());
        }
        if (state.failedScript() != null) {
            builder.withDetail("failedScript", state.failedScript());
        }
        if (state.message() != null) {
            builder.withDetail("message", state.message());
        }
        return builder.build();
    }
}
