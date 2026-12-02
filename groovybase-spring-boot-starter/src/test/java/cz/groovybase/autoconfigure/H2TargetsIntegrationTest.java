package cz.groovybase.autoconfigure;

import java.util.Map;

class H2TargetsIntegrationTest extends AbstractTargetsIntegrationTest {

    @Override
    protected Map<String, String> freshDatabase() {
        return TestDatabases.h2();
    }
}
