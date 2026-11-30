package cz.groovybase.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import cz.groovybase.jpaapp.JpaTestApplication;
import cz.groovybase.runner.MigrationPhase;

/**
 * Scripts in an application whose transaction manager is a {@code JpaTransactionManager}: work done
 * through JPA beans, through {@code jdbc} and the changelog record must commit or roll back together.
 */
@Timeout(120)
class JpaIntegrationTest extends AbstractGroovyBaseIntegrationTest {

    @Override
    protected Class<?> applicationClass() {
        return JpaTestApplication.class;
    }

    @Override
    protected Map<String, String> newDatabase() {
        return TestDatabases.h2();
    }

    private ConfigurableApplicationContext startJpa(String... properties) {
        String[] all = new String[properties.length + 1];
        all[0] = "spring.jpa.hibernate.ddl-auto=update";
        System.arraycopy(properties, 0, all, 1, properties.length);
        return start(all);
    }

    private static List<String> customers(ConfigurableApplicationContext context) {
        return jdbc(context).queryForList("SELECT NAME FROM CUSTOMER ORDER BY NAME", String.class);
    }

    @Test
    void scriptWorksWithRepositoriesAndJdbcInOneTransaction() {
        script("customers.groovy", """
                import cz.groovybase.jpaapp.Customer
                import cz.groovybase.jpaapp.CustomerRepository
                import cz.groovybase.jpaapp.CustomerService

                ctx.getBean(CustomerRepository).save(new Customer('Alice'))
                ctx.getBean(CustomerService).register('Bob')
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('customers loaded')")
                """);

        ConfigurableApplicationContext context = startJpa();

        assertThat(context.getBean(PlatformTransactionManager.class)).isInstanceOf(JpaTransactionManager.class);
        assertThat(state(context).phase()).as(String.valueOf(state(context).message()))
                .isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(customers(context)).containsExactly("Alice", "Bob");
        assertThat(events(context)).containsExactly("customers loaded");
        assertThat(changelogRow(context, "P:customers.groovy").get("status")).isEqualTo("SUCCESS");
        assertThat(exitCodes(context)).isEmpty();
    }

    @Test
    void failingScriptRollsBackJpaAndJdbcWorkAndIsRecordedAsFailed() {
        script("customers.groovy", """
                import cz.groovybase.jpaapp.Customer
                import cz.groovybase.jpaapp.CustomerRepository
                import cz.groovybase.jpaapp.CustomerService

                ctx.getBean(CustomerRepository).saveAndFlush(new Customer('Alice'))
                ctx.getBean(CustomerService).register('Bob')
                jdbc.update("INSERT INTO EVENTS (MESSAGE) VALUES ('customers loaded')")
                throw new IllegalStateException('customer import failed')
                """);

        ConfigurableApplicationContext first = startJpa();

        assertThat(exitCodes(first)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(customers(first)).isEmpty();
        assertThat(events(first)).isEmpty();
        Map<String, Object> row = changelogRow(first, "P:customers.groovy");
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat((String) row.get("error_message")).contains("customer import failed");
        first.close();

        script("customers.groovy", """
                import cz.groovybase.jpaapp.CustomerService

                ctx.getBean(CustomerService).register('Carol')
                """);
        ConfigurableApplicationContext second = startJpa();

        assertThat(state(second).phase()).isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(customers(second)).containsExactly("Carol");
        assertThat(changelogRow(second, "P:customers.groovy").get("status")).isEqualTo("SUCCESS");
    }

    @Test
    void scriptWithoutTransactionLetsTheServicesCommitOnTheirOwn() {
        script("customers.groovy", """
                // groovybase: transactional=false
                import cz.groovybase.jpaapp.CustomerService

                ctx.getBean(CustomerService).register('Alice')
                throw new IllegalStateException('failed after the first customer')
                """);

        ConfigurableApplicationContext context = startJpa();

        assertThat(exitCodes(context)).containsExactly(ExitCodes.SCRIPT_FAILED);
        assertThat(customers(context)).containsExactly("Alice");
        assertThat(changelogRow(context, "P:customers.groovy").get("status")).isEqualTo("FAILED");
    }

    @Test
    void scriptCanSplitItsWorkIntoTransactionsWithTx() {
        script("customers.groovy", """
                // groovybase: transactional=false
                import cz.groovybase.jpaapp.Customer
                import cz.groovybase.jpaapp.CustomerRepository

                def repository = ctx.getBean(CustomerRepository)
                ['Alice', 'Bob', 'Carol'].each { name ->
                    try {
                        tx.executeWithoutResult {
                            repository.save(new Customer(name))
                            if (name == 'Bob') {
                                throw new IllegalStateException('Bob is rejected')
                            }
                        }
                    }
                    catch (IllegalStateException rejected) {
                        log.warn('skipped {}', name)
                    }
                }
                """);

        ConfigurableApplicationContext context = startJpa();

        assertThat(state(context).phase()).as(String.valueOf(state(context).message()))
                .isEqualTo(MigrationPhase.SUCCEEDED);
        assertThat(customers(context)).containsExactly("Alice", "Carol");
    }
}
