package cz.groovybase.changelog;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class MysqlJdbcChangelogRepositoryTest extends AbstractJdbcChangelogRepositoryTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.mysql();
    }

    @Override
    protected String schema() {
        return "test";
    }
}
