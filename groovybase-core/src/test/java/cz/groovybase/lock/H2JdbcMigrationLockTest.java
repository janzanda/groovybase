package cz.groovybase.lock;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class H2JdbcMigrationLockTest extends AbstractJdbcMigrationLockTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.h2();
    }
}
