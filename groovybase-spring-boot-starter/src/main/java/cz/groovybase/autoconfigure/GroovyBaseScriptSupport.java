package cz.groovybase.autoconfigure;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The {@code jdbc} and {@code tx} objects handed to scripts. {@code tx} is also the transaction the
 * runner wraps transactional scripts in.
 *
 * <p>They are deliberately not exposed as {@code JdbcTemplate} / {@code TransactionTemplate} beans,
 * so that they never compete with the application's own beans of those types.
 *
 * @param jdbcTemplate        the application's {@code JdbcTemplate} if it has exactly one, otherwise
 *                            one created on the application's data source; {@code null} if the
 *                            application has no data source
 * @param transactionTemplate transactions of the application's transaction manager if it has exactly
 *                            one, otherwise plain JDBC transactions on the data source; {@code null}
 *                            if the application has neither
 */
public record GroovyBaseScriptSupport(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
}
