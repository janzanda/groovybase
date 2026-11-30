package cz.groovybase.mongodb;

/**
 * Validation of collection names that come from configuration.
 */
final class MongoNames {

    private MongoNames() {
    }

    /** A collection name MongoDB accepts for an application collection. */
    static String requireValidCollection(String collection) {
        if (collection == null || collection.isBlank() || collection.contains("$") || collection.indexOf('\0') >= 0
                || collection.startsWith("system.")) {
            throw new IllegalArgumentException("Invalid collection name '" + collection
                    + "': it must not be empty, contain '$' or start with 'system.'");
        }
        return collection;
    }
}
