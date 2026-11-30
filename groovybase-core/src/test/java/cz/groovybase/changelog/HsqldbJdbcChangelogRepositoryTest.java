package cz.groovybase.changelog;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class HsqldbJdbcChangelogRepositoryTest extends AbstractJdbcChangelogRepositoryTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.hsqldb();
    }

    @Override
    protected boolean inMemory() {
        return true;
    }
}
