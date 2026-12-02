package cz.groovybase.autoconfigure;

import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import cz.groovybase.Internal;

/**
 * In mode {@code run-once} the application is a job: it must not open a web server port. This sets
 * {@code spring.main.web-application-type=none} before Spring Boot decides what kind of application
 * context to create.
 *
 * <p>It runs after the configuration files have been loaded, so the mode can also come from
 * {@code application.yml} or a profile-specific file, not only from the command line.
 */
@Internal
public class GroovyBaseRunOnceEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String PROPERTY_SOURCE_NAME = "groovybaseRunOnce";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!GroovyBaseEnabledCondition.isEnabled(environment)
                || GroovyBaseEnabledCondition.mode(environment) != GroovyBaseMode.RUN_ONCE
                || environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            return;
        }
        environment.getPropertySources().addFirst(
                new MapPropertySource(PROPERTY_SOURCE_NAME, Map.of("spring.main.web-application-type", "none")));
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
