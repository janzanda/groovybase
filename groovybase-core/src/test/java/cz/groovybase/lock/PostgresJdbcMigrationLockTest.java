package cz.groovybase.lock;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class PostgresJdbcMigrationLockTest extends AbstractJdbcMigrationLockTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.postgres();
    }
}
