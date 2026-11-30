package cz.groovybase.lock;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class MysqlJdbcMigrationLockTest extends AbstractJdbcMigrationLockTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.mysql();
    }
}
