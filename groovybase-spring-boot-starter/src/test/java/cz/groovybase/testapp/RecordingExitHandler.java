package cz.groovybase.testapp;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import cz.groovybase.autoconfigure.ExitHandler;

/**
 * Remembers the exit code instead of ending the JVM that runs the tests.
 */
public class RecordingExitHandler implements ExitHandler {

    private final List<Integer> exitCodes = new CopyOnWriteArrayList<>();

    @Override
    public void exit(int exitCode) {
        this.exitCodes.add(exitCode);
    }

    public List<Integer> exitCodes() {
        return this.exitCodes;
    }
}
