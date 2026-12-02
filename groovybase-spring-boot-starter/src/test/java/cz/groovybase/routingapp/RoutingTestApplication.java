package cz.groovybase.routingapp;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * An application whose data is spread over several databases: its only {@code DataSource} bean leads to
 * the database chosen for the calling thread, and nowhere on a thread that has none chosen. The
 * databases come from {@code test.databases} (names) and {@code test.database.<name>.url},
 * {@code .username}, {@code .password}. All it does for groovybase is to list them as targets. Its beans
 * are in {@link RoutingConfiguration}.
 */
@SpringBootApplication(excludeName = { "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration",
        "org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration" })
public class RoutingTestApplication {
}
