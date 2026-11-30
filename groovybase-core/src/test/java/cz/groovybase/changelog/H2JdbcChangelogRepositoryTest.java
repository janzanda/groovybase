package cz.groovybase.changelog;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class H2JdbcChangelogRepositoryTest extends AbstractJdbcChangelogRepositoryTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.h2();
    }

    @Override
    protected boolean inMemory() {
        return true;
    }
}
