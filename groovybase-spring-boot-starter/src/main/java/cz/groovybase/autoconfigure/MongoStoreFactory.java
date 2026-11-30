package cz.groovybase.autoconfigure;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.mongodb.MongoDatabaseFactory;

import com.mongodb.client.MongoDatabase;

import cz.groovybase.mongodb.MongoChangelogRepository;
import cz.groovybase.mongodb.MongoMigrationLock;

/**
 * The MongoDB store: two collections in the database Spring Data MongoDB is connected to. Their names
 * are {@code groovybase.table} and {@code groovybase.lock-table}.
 */
class MongoStoreFactory implements GroovyBaseStoreFactory {

    private final ObjectProvider<MongoDatabaseFactory> databaseFactory;

    MongoStoreFactory(ObjectProvider<MongoDatabaseFactory> databaseFactory) {
        this.databaseFactory = databaseFactory;
    }

    @Override
    public StoreType type() {
        return StoreType.MONGODB;
    }

    @Override
    public boolean isAvailable() {
        return this.databaseFactory.getIfUnique() != null;
    }

    @Override
    public String requirement() {
        return "MongoDatabaseFactory bean (a MongoDB database configured for Spring Data MongoDB)";
    }

    @Override
    public GroovyBaseStore create(GroovyBaseProperties properties, String instanceId) {
        MongoDatabase database = this.databaseFactory.getObject().getMongoDatabase();
        return new GroovyBaseStore(StoreType.MONGODB,
                "the collections " + properties.getTable() + " and " + properties.getLockTable()
                        + " of the MongoDB database " + database.getName(),
                new MongoChangelogRepository(database, properties.getTable()),
                new MongoMigrationLock(database, properties.getLockTable(), instanceId, properties.getLockTtl()));
    }
}
