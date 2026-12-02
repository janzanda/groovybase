package cz.groovybase.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import cz.groovybase.changelog.ChangelogEntry;

class JdbcSchemaTest {

    /**
     * An entry of the changelog cuts its error message to a length of its own. The column is declared here,
     * with a number of its own, and has to be exactly that wide.
     */
    @ParameterizedTest
    @EnumSource(DatabasePlatform.class)
    void errorMessageColumnIsAsWideAsTheLongestErrorMessageOfAnEntry(DatabasePlatform platform) {
        assertThat(JdbcSchema.changelogTable(platform, "T"))
                .contains(" ERROR_MESSAGE " + platform.varchar(ChangelogEntry.MAX_ERROR_LENGTH) + ", ");
    }

    /** The DDL with standard SQL type names; databases groovybase does not recognise get it. */
    @Test
    void genericDdlIsStandardSql() {
        assertThat(JdbcSchema.changelogTable(DatabasePlatform.GENERIC, "GB_CHANGELOG"))
                .isEqualTo("CREATE TABLE GB_CHANGELOG (SCRIPT_ID VARCHAR(200) NOT NULL, SCRIPT_TYPE VARCHAR(10) NOT NULL, "
                        + "DESCRIPTION VARCHAR(200) NOT NULL, FILE_NAME VARCHAR(255) NOT NULL, "
                        + "CHECKSUM VARCHAR(64) NOT NULL, STATUS VARCHAR(10) NOT NULL, EXECUTED_AT TIMESTAMP NOT NULL, "
                        + "DURATION_MS BIGINT NOT NULL, ERROR_MESSAGE VARCHAR(2000), EXECUTED_BY VARCHAR(255) NOT NULL, "
                        + "EXEC_COUNT INTEGER NOT NULL, CONSTRAINT PK_GB_CHANGELOG PRIMARY KEY (SCRIPT_ID))");
        assertThat(JdbcSchema.lockTable(DatabasePlatform.GENERIC, "GB_LOCK"))
                .isEqualTo("CREATE TABLE GB_LOCK (ID INTEGER NOT NULL, LOCKED_BY VARCHAR(255), LOCKED_AT BIGINT, "
                        + "EXPIRES_AT BIGINT, CONSTRAINT PK_GB_LOCK PRIMARY KEY (ID))");
    }

    @Test
    void postgresAndH2KeepTheGenericDdl() {
        for (DatabasePlatform platform : new DatabasePlatform[] { DatabasePlatform.POSTGRESQL, DatabasePlatform.H2 }) {
            assertThat(JdbcSchema.changelogTable(platform, "T"))
                    .isEqualTo(JdbcSchema.changelogTable(DatabasePlatform.GENERIC, "T"));
            assertThat(JdbcSchema.lockTable(platform, "T")).isEqualTo(JdbcSchema.lockTable(DatabasePlatform.GENERIC, "T"));
        }
    }

    @Test
    void platformsUseTheirOwnColumnTypes() {
        assertThat(JdbcSchema.changelogTable(DatabasePlatform.ORACLE, "T")).contains("SCRIPT_ID VARCHAR2(200 CHAR) NOT NULL")
                .contains("EXECUTED_AT TIMESTAMP(6) NOT NULL").contains("DURATION_MS NUMBER(38) NOT NULL")
                .contains("EXEC_COUNT NUMBER(38) NOT NULL").doesNotContain("BIGINT");
        assertThat(JdbcSchema.changelogTable(DatabasePlatform.SQLSERVER, "T")).contains("SCRIPT_ID NVARCHAR(200) NOT NULL")
                .contains("EXECUTED_AT DATETIME2 NOT NULL").doesNotContain("TIMESTAMP");
        assertThat(JdbcSchema.changelogTable(DatabasePlatform.MYSQL, "T")).contains("EXECUTED_AT DATETIME(6) NOT NULL")
                .doesNotContain("TIMESTAMP");
        assertThat(JdbcSchema.lockTable(DatabasePlatform.ORACLE, "T")).contains("LOCKED_AT NUMBER(38)")
                .contains("ID NUMBER(38) NOT NULL");
    }

    @Test
    void constraintNameIsDerivedFromTheTableWithoutItsSchema() {
        assertThat(JdbcSchema.changelogTable(DatabasePlatform.GENERIC, "APP.MY_LOG"))
                .startsWith("CREATE TABLE APP.MY_LOG (").contains("CONSTRAINT PK_MY_LOG PRIMARY KEY (SCRIPT_ID)");
    }

    @Test
    void tableNamesMustBeIdentifiers() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> JdbcSchema.changelogTable(DatabasePlatform.GENERIC, "T; DROP TABLE X"));
        assertThatIllegalArgumentException().isThrownBy(() -> JdbcSchema.lockRow("T (ID) VALUES (2); --"));
    }

    /**
     * The scripts in the jar are what {@link JdbcSchema#script} produces. After the DDL was changed on
     * purpose, run this test once with {@code -Dgroovybase.schema.write=true} to write them again.
     */
    @ParameterizedTest
    @EnumSource(DatabasePlatform.class)
    void shippedScriptMatchesTheDdlThatIsExecuted(DatabasePlatform platform) throws IOException {
        String expected = JdbcSchema.script(platform, JdbcSchema.DEFAULT_CHANGELOG_TABLE, JdbcSchema.DEFAULT_LOCK_TABLE);
        String shipped;
        if (Boolean.getBoolean("groovybase.schema.write")) {
            Path file = Path.of("src/main/resources", JdbcSchema.scriptLocation(platform));
            Files.createDirectories(file.getParent());
            Files.writeString(file, expected);
            shipped = Files.readString(file);
        }
        else {
            try (InputStream stream = getClass().getClassLoader().getResourceAsStream(JdbcSchema.scriptLocation(platform))) {
                assertThat(stream).as("script %s", JdbcSchema.scriptLocation(platform)).isNotNull();
                shipped = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        assertThat(shipped).isEqualTo(expected);
        // The one-line statements groovybase executes are the same DDL without the layout.
        String compact = expected.replaceAll("\\s+", "");
        assertThat(compact)
                .contains(JdbcSchema.changelogTable(platform, JdbcSchema.DEFAULT_CHANGELOG_TABLE).replaceAll("\\s+", "")
                        + ";")
                .contains(JdbcSchema.lockTable(platform, JdbcSchema.DEFAULT_LOCK_TABLE).replaceAll("\\s+", "") + ";")
                .contains(JdbcSchema.lockRow(JdbcSchema.DEFAULT_LOCK_TABLE).replaceAll("\\s+", "") + ";");
    }
}
