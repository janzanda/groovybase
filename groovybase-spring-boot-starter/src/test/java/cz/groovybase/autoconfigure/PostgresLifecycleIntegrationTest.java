package cz.groovybase.autoconfigure;

import java.util.Map;

class PostgresLifecycleIntegrationTest extends AbstractLifecycleIntegrationTest {

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.postgres();
    }
}
