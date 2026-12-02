package cz.groovybase.targets;

import java.util.function.Consumer;

import javax.sql.DataSource;

/** What {@link MigrationTarget#of} creates. */
final class SimpleMigrationTarget implements MigrationTarget {

    private final String name;

    private final DataSource dataSource;

    private final Consumer<Runnable> context;

    SimpleMigrationTarget(String name, DataSource dataSource, Consumer<Runnable> context) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("A target needs a name");
        }
        if (dataSource == null) {
            throw new IllegalArgumentException("Target '" + name + "' needs a DataSource");
        }
        if (context == null) {
            throw new IllegalArgumentException("Target '" + name + "' needs a function to run its work in;"
                    + " leave the argument out if there is nothing to set up");
        }
        this.name = name;
        this.dataSource = dataSource;
        this.context = context;
    }

    @Override
    public String name() {
        return this.name;
    }

    @Override
    public DataSource dataSource() {
        return this.dataSource;
    }

    @Override
    public void inContext(Runnable work) {
        this.context.accept(work);
    }

    @Override
    public String toString() {
        return "target '" + this.name + "'";
    }
}
