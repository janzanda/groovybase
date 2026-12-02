package cz.groovybase.changelog;

import java.util.Collection;
import java.util.Map;

/**
 * Record of executed scripts. There is one entry per script; executing a script again (retry after a
 * failure, changed repeatable script) replaces its entry and increments its execution counter.
 */
public interface ChangelogRepository {

    /** Creates the changelog table (or whatever the store keeps the changelog in) if it does not exist yet. */
    void ensureTable();

    /** All entries keyed by script identity. */
    Map<String, ChangelogEntry> findAll();

    /**
     * Whether {@link #record} can take part in the transaction a script runs in. That is only possible
     * when the changelog is stored in the database those transactions run on. A repository that keeps
     * the changelog elsewhere (another database, a file, a document store) returns {@code false}; its
     * records are then written with {@link #recordInNewTransaction} after the script, and its
     * transaction, have finished, and {@link #record} is never called.
     */
    default boolean joinsScriptTransaction() {
        return true;
    }

    /**
     * Stores the entry using the caller's transaction, so that the record commits (or rolls back)
     * together with the work of the script. Must be called inside a transaction.
     */
    void record(ChangelogEntry entry);

    /**
     * Stores the entry in a separate transaction that commits immediately. Used for failures and for
     * scripts that run without a transaction. Must not be called while a script transaction is active.
     */
    void recordInNewTransaction(ChangelogEntry entry);

    /**
     * Deletes the entries of the given scripts, in a transaction of its own that commits immediately.
     * Called for entries that have no script any more, and only if the application asked for them to be
     * removed; never while a script transaction is active.
     *
     * <p>A repository that does not implement it leaves such entries where they are.
     *
     * @param scriptIds identities of the entries to delete; one that has no entry is ignored
     * @throws UnsupportedOperationException if this repository cannot delete entries
     */
    default void delete(Collection<String> scriptIds) {
        throw new UnsupportedOperationException(getClass().getName() + " cannot delete changelog entries");
    }
}
