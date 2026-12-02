package cz.groovybase.autoconfigure;

import java.util.Map;

class PostgresTargetsIntegrationTest extends AbstractTargetsIntegrationTest {

    @Override
    protected Map<String, String> freshDatabase() {
        return TestDatabases.postgres();
    }
}
