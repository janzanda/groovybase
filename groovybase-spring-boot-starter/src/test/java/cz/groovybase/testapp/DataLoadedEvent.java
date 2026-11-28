package cz.groovybase.testapp;

import org.springframework.context.ApplicationEvent;

/**
 * An application-specific event used as {@code groovybase.trigger-event} in tests.
 */
public class DataLoadedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    public DataLoadedEvent(Object source) {
        super(source);
    }
}
