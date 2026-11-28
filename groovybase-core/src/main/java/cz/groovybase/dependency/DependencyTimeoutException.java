package cz.groovybase.dependency;

import java.util.List;

import cz.groovybase.GroovyBaseException;

/**
 * Some dependencies did not become available within the configured time.
 */
public class DependencyTimeoutException extends GroovyBaseException {

    private static final long serialVersionUID = 1L;

    private final transient List<String> unavailable;

    public DependencyTimeoutException(String message, List<String> unavailable) {
        super(message);
        this.unavailable = List.copyOf(unavailable);
    }

    /** Names of the dependencies that were still unavailable. */
    public List<String> unavailable() {
        return this.unavailable;
    }
}
