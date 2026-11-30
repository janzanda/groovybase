package cz.groovybase.changelog;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class MariadbJdbcChangelogRepositoryTest extends AbstractJdbcChangelogRepositoryTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.mariadb();
    }

    @Override
    protected String schema() {
        return "test";
    }
}
