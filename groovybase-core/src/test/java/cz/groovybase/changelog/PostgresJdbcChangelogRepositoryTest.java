package cz.groovybase.changelog;

import javax.sql.DataSource;

import cz.groovybase.testsupport.TestDatabases;

class PostgresJdbcChangelogRepositoryTest extends AbstractJdbcChangelogRepositoryTest {

    @Override
    protected DataSource dataSource() {
        return TestDatabases.postgres();
    }
}
