package cz.groovybase.mongodb;

import com.mongodb.client.MongoDatabase;

class StandaloneMongoChangelogRepositoryTest extends AbstractMongoChangelogRepositoryTest {

    @Override
    protected MongoDatabase database() {
        return MongoTestDatabases.standalone();
    }
}
