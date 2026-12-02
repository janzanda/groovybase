package cz.groovybase.autoconfigure;

import java.util.LinkedHashMap;
import java.util.Map;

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
 *
 * <p>For a run over several targets the health is the one of the run as a whole, and the detail
 * {@code targets} has the same details for every target, by its name.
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
        Health.Builder builder = switch (state.phase()) {
            case SUCCEEDED, SKIPPED -> Health.up();
            case FAILED -> Health.down();
            default -> this.blockReadiness ? Health.outOfService() : Health.up();
        };
        details(state).forEach(builder::withDetail);
        Map<String, MigrationState> targets = this.stateHolder.targets();
        if (!targets.isEmpty()) {
            Map<String, Object> byName = new LinkedHashMap<>();
            targets.forEach((name, target) -> byName.put(name, details(target)));
            builder.withDetail("targets", byName);
        }
        return builder.build();
    }

    /** What is said about one state: the one of the run, or the one of a target. */
    private static Map<String, Object> details(MigrationState state) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("state", switch (state.phase()) {
            case SUCCEEDED -> "ok";
            case SKIPPED -> "skipped";
            case FAILED -> "failed";
            case PENDING -> "pending";
            default -> "running";
        });
        details.put("phase", state.phase().name());
        if (state.startedAt() != null) {
            details.put("startedAt", state.startedAt().toString());
        }
        if (state.finishedAt() != null) {
            details.put("finishedAt", state.finishedAt().toString());
        }
        if (state.phase().isActive() || state.phase().isFinished()) {
            details.put("executedScripts", state.executed());
            details.put("plannedScripts", state.planned());
        }
        if (state.currentScript() != null) {
            details.put("currentScript", state.currentScript());
        }
        if (state.failureKind() != null) {
            details.put("failure", state.failureKind().name());
        }
        if (state.failedScript() != null) {
            details.put("failedScript", state.failedScript());
        }
        if (state.message() != null) {
            details.put("message", state.message());
        }
        return details;
    }
}
