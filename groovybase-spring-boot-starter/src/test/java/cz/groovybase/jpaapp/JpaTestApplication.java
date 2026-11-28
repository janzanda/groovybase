package cz.groovybase.jpaapp;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import cz.groovybase.testapp.RecordingExitHandler;

/**
 * An application that uses JPA, so its transaction manager is a {@code JpaTransactionManager}.
 */
@SpringBootApplication
public class JpaTestApplication {

    @Bean
    RecordingExitHandler recordingExitHandler() {
        return new RecordingExitHandler();
    }
}
