package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import cz.groovybase.runner.MigrationPhase;
import cz.groovybase.runner.MigrationStateHolder;
import cz.groovybase.testapp.TestApplication;

/**
 * The starter in an ordinary {@code @SpringBootTest} of an application, configured the way the
 * README recommends for tests: the scripts from the default classpath location have run by the time
 * the test methods start.
 */
@SpringBootTest(classes = TestApplication.class, properties = { "groovybase.fail-action=exception",
        "spring.datasource.url=jdbc:h2:mem:springboottest;DB_CLOSE_DELAY=-1", "spring.datasource.username=sa",
        "spring.main.banner-mode=off", "logging.level.root=WARN" })
class SpringBootTestUsageTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MigrationStateHolder state;

    @Test
    void scriptsHaveRunWhenTheTestStarts() {
        assertThat(this.state.get().phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(this.jdbc.queryForList("SELECT NAME FROM APP_ROLE ORDER BY NAME", String.class))
                .containsExactly("ADMIN", "EDITOR", "READER");
        assertThat(this.jdbc.queryForList("SELECT SCRIPT_ID FROM GB_CHANGELOG ORDER BY SCRIPT_ID", String.class))
                .containsExactly("P:init-roles.groovy", "P:refresh-role-descriptions.groovy");
    }
}
