package cz.groovybase.targets;

import java.time.Duration;

import cz.groovybase.changelog.JdbcChangelogRepository;
import cz.groovybase.lock.HeartbeatMigrationLock;
import cz.groovybase.lock.JdbcMigrationLock;

/**
 * How a run over the targets of a {@link MigrationTargetProvider} is set up. The changelog and the lock
 * of a target are two tables in the database of the target; the names are the same in every target.
 *
 * @param changelogTable name of the changelog table
 * @param lockTable      name of the lock table
 * @param lockTtl        time after which a lock that is not renewed may be taken over
 * @param onFailure      what to do with the remaining targets when one fails
 */
public record TargetSettings(String changelogTable, String lockTable, Duration lockTtl,
        TargetFailureAction onFailure) {

    /** The default table names and time-to-live; the run stops at the first target that fails. */
    public static TargetSettings defaults() {
        return new TargetSettings(JdbcChangelogRepository.DEFAULT_TABLE, JdbcMigrationLock.DEFAULT_TABLE,
                HeartbeatMigrationLock.DEFAULT_TTL, TargetFailureAction.STOP);
    }
}
