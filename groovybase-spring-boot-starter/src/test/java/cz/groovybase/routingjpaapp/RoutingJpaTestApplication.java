package cz.groovybase.routingjpaapp;

import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

import cz.groovybase.jpaapp.Customer;
import cz.groovybase.jpaapp.CustomerService;
import cz.groovybase.routingapp.RoutingConfiguration;

/**
 * The application of {@link RoutingConfiguration} with JPA: its transaction manager is a
 * {@code JpaTransactionManager} on the routing data source. The entities, the repositories and the
 * service are the ones of {@code JpaTestApplication}.
 */
@SpringBootApplication(excludeName = { "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration",
        "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration" })
@AutoConfigurationPackage(basePackageClasses = Customer.class)
@Import({ RoutingConfiguration.class, CustomerService.class })
public class RoutingJpaTestApplication {
}
