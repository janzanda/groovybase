package cz.groovybase.autoconfigure;

import java.util.Map;

class H2LifecycleIntegrationTest extends AbstractLifecycleIntegrationTest {

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }
}
