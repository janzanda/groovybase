package cz.groovybase.mongodb;

import com.mongodb.client.MongoDatabase;

class ReplicaSetMongoMigrationLockTest extends AbstractMongoMigrationLockTest {

    @Override
    protected MongoDatabase database() {
        return MongoTestDatabases.replicaSet();
    }
}
