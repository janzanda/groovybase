package cz.groovybase.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

import cz.groovybase.testsupport.TestDatabases;

class DatabasePlatformTest {

    @ParameterizedTest
    @CsvSource(textBlock = """
            PostgreSQL,                 POSTGRESQL
            H2,                         H2
            HSQL Database Engine,       HSQLDB
            MySQL,                      MYSQL
            MariaDB,                    MARIADB
            SQLite,                     SQLITE
            Oracle,                     ORACLE
            Microsoft SQL Server,       SQLSERVER
            DB2/LINUXX8664,             DB2
            DB2 UDB for AS/400,         DB2
            Some Other Database,        GENERIC
            """)
    void recognisesTheProductNamesOfTheDrivers(String productName, DatabasePlatform expected) {
        assertThat(DatabasePlatform.fromProductName(productName)).isEqualTo(expected);
    }

    @Test
    void unknownAndMissingProductNamesAreGeneric() {
        assertThat(DatabasePlatform.fromProductName(null)).isEqualTo(DatabasePlatform.GENERIC);
        assertThat(DatabasePlatform.fromProductName("")).isEqualTo(DatabasePlatform.GENERIC);
    }

    @Test
    void detectsEmbeddedDatabases() {
        assertThat(detect(TestDatabases.h2())).isEqualTo(DatabasePlatform.H2);
        assertThat(detect(TestDatabases.hsqldb())).isEqualTo(DatabasePlatform.HSQLDB);
        assertThat(detect(TestDatabases.sqlite())).isEqualTo(DatabasePlatform.SQLITE);
    }

    @Test
    void detectsPostgres() {
        assertThat(detect(TestDatabases.postgres())).isEqualTo(DatabasePlatform.POSTGRESQL);
    }

    @Test
    void detectsMysql() {
        assertThat(detect(TestDatabases.mysql())).isEqualTo(DatabasePlatform.MYSQL);
    }

    @Test
    void detectsMariadb() {
        assertThat(detect(TestDatabases.mariadb())).isEqualTo(DatabasePlatform.MARIADB);
    }

    private static DatabasePlatform detect(DataSource dataSource) {
        return DatabasePlatform.detect(new JdbcTemplate(dataSource));
    }

    /**
     * The suite does not run against these two databases, so the statements are at least kept from
     * changing unnoticed.
     */
    @Test
    void oracleAndSqlServerReadTheTimeOfTheLockWithAQueryInUtc() {
        assertThat(DatabasePlatform.ORACLE.currentTimeMillisQuery()).isEqualTo(
                "SELECT ROUND((CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS DATE) - DATE '1970-01-01') * 86400000) FROM DUAL");
        assertThat(DatabasePlatform.SQLSERVER.currentTimeMillisQuery())
                .isEqualTo("SELECT DATEDIFF_BIG(ms, '1970-01-01', SYSUTCDATETIME())");
    }

    @Test
    void onlyOracleLimitsTheBytesOfATextColumn() {
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            assertThat(platform.maxVarcharBytes()).as(platform.name())
                    .isEqualTo(platform == DatabasePlatform.ORACLE ? 4000 : 0);
        }
    }
}
