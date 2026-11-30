package cz.groovybase.mongodb;

import com.mongodb.client.MongoDatabase;

class ReplicaSetMongoChangelogRepositoryTest extends AbstractMongoChangelogRepositoryTest {

    @Override
    protected MongoDatabase database() {
        return MongoTestDatabases.replicaSet();
    }
}
