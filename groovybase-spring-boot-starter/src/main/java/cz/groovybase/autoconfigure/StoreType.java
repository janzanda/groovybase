package cz.groovybase.autoconfigure;

/**
 * Where groovybase keeps its changelog and its lock.
 */
public enum StoreType {

    /**
     * Decide from what the application has: its database if it has a {@code DataSource}, otherwise
     * MongoDB if the MongoDB store is available, otherwise a local embedded database.
     */
    AUTO,

    /** Two tables in the database of the application. */
    JDBC,

    /** Two collections in the MongoDB database of the application (module {@code groovybase-mongodb}). */
    MONGODB,

    /**
     * A private embedded database (H2 or SQLite) in a local directory. Meant for applications that
     * have no database; the file is not shared between machines.
     */
    LOCAL
}
