package cz.groovybase.mongoapp;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import cz.groovybase.testapp.RecordingExitHandler;

/**
 * An application that keeps its data in MongoDB. Whether it also has a relational database is up to
 * the test: the data source auto-configuration is excluded with a property, not here.
 */
@SpringBootApplication(excludeName = { "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration" })
public class MongoTestApplication {

    @Bean
    RecordingExitHandler recordingExitHandler() {
        return new RecordingExitHandler();
    }
}
