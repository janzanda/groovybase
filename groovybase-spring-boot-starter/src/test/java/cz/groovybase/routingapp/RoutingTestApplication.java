package cz.groovybase.routingapp;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * An application whose data is spread over several databases: its only {@code DataSource} bean leads to
 * the database chosen for the calling thread, and nowhere on a thread that has none chosen. The
 * databases come from {@code test.databases} (names) and {@code test.database.<name>.url},
 * {@code .username}, {@code .password}. All it does for groovybase is to list them as targets. Its beans
 * are in {@link RoutingConfiguration}.
 */
@SpringBootApplication(excludeName = { "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
        "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration",
        "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration" })
public class RoutingTestApplication {
}
