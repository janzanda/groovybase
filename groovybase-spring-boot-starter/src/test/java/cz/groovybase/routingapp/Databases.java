package cz.groovybase.routingapp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

/**
 * The databases of {@link RoutingTestApplication} and the one the calling thread works with, the way
 * an application with one database per tenant keeps them.
 */
public class Databases {

    private final Map<String, DataSource> dataSources;

    private final ThreadLocal<String> current = new ThreadLocal<>();

    public Databases(Map<String, DataSource> dataSources) {
        this.dataSources = new LinkedHashMap<>(dataSources);
    }

    public List<String> names() {
        return List.copyOf(this.dataSources.keySet());
    }

    /** The database of the given name itself. */
    public DataSource get(String name) {
        return this.dataSources.get(name);
    }

    public Map<String, DataSource> all() {
        return Map.copyOf(this.dataSources);
    }

    /** Name of the database the calling thread works with, {@code null} if it has none chosen. */
    public String current() {
        return this.current.get();
    }

    /** Runs the work with the data source of the application leading to the given database. */
    public void runWith(String name, Runnable work) {
        String outer = this.current.get();
        this.current.set(name);
        try {
            work.run();
        }
        finally {
            if (outer != null) {
                this.current.set(outer);
            }
            else {
                this.current.remove();
            }
        }
    }
}
