package cz.groovybase.jpaapp;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import cz.groovybase.testapp.RecordingExitHandler;

/**
 * An application that uses JPA, so its transaction manager is a {@code JpaTransactionManager}.
 * MongoDB is on the test classpath only for {@code MongoTestApplication} and is switched off here.
 */
@SpringBootApplication(excludeName = { "org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration" })
public class JpaTestApplication {

    @Bean
    RecordingExitHandler recordingExitHandler() {
        return new RecordingExitHandler();
    }
}
