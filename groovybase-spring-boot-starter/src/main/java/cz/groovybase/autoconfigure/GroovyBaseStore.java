package cz.groovybase.autoconfigure;

import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.lock.MigrationLock;

/**
 * The storage chosen for this application: the changelog and the lock always come as a pair.
 *
 * @param type        the kind of storage, never {@link StoreType#AUTO}
 * @param description where the data is, for log messages
 * @param changelog   the changelog
 * @param lock        the lock
 */
public record GroovyBaseStore(StoreType type, String description, ChangelogRepository changelog, MigrationLock lock) {
}
