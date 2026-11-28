package cz.groovybase.testapp;

/**
 * An event that is not an {@code ApplicationEvent}, used as {@code groovybase.trigger-event} in tests.
 */
public record PlainTriggerEvent(String reason) {
}
