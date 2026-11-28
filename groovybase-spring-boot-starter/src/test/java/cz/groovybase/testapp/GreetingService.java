package cz.groovybase.testapp;

/**
 * A bean of the test application that scripts look up in the application context.
 */
public class GreetingService {

    public String greet(String who) {
        return "Hello, " + who + "!";
    }
}
