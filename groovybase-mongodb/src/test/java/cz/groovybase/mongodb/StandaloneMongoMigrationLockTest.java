package cz.groovybase.mongodb;

import com.mongodb.client.MongoDatabase;

class StandaloneMongoMigrationLockTest extends AbstractMongoMigrationLockTest {

    @Override
    protected MongoDatabase database() {
        return MongoTestDatabases.standalone();
    }
}
