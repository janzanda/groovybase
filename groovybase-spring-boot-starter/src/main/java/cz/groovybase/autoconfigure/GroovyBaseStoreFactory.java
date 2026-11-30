package cz.groovybase.autoconfigure;

/**
 * Creates the store of one {@link StoreType} that needs more than groovybase itself brings along.
 * Optional integrations (MongoDB) register a bean of this type.
 */
public interface GroovyBaseStoreFactory {

    /** The kind of storage this factory creates. */
    StoreType type();

    /**
     * Whether the application has what this store needs (for MongoDB, a connection to a database).
     * Decides whether the store is a candidate for {@code groovybase.store=auto}.
     */
    boolean isAvailable();

    /** What is missing if {@link #isAvailable()} is {@code false}, for the error message. */
    String requirement();

    /**
     * Creates the store.
     *
     * @param instanceId identification of this instance, the owner of the lock
     */
    GroovyBaseStore create(GroovyBaseProperties properties, String instanceId);
}
