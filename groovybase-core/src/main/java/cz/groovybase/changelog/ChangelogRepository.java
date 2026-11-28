package cz.groovybase.changelog;

import java.util.Map;

/**
 * Record of executed scripts. There is one entry per script; executing a script again (retry after a
 * failure, changed repeatable script) replaces its entry and increments its execution counter.
 */
public interface ChangelogRepository {

    /** Creates the changelog table if it does not exist yet. */
    void ensureTable();

    /** All entries keyed by script identity. */
    Map<String, ChangelogEntry> findAll();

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
}
