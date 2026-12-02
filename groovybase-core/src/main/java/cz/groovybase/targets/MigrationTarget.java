package cz.groovybase.targets;

import java.util.function.Consumer;

import javax.sql.DataSource;

/**
 * One database the scripts are run on. An application whose data is spread over several databases lists
 * them with a {@link MigrationTargetProvider}; the scripts are then run once for every target, and each
 * target has a changelog and a lock of its own, in its own database.
 *
 * <p>Scripts keep working with what the application gives them ({@code jdbc}, {@code tx}, the beans of
 * {@code ctx}). In an application that reaches its databases through one routing {@code DataSource},
 * {@link #inContext(Runnable)} is what makes that data source lead to this target while the scripts run.
 */
public interface MigrationTarget {

    /** Name of the script variable that holds the target the script is being run on. */
    String VARIABLE = "target";

    /** Key of the logging context (MDC) that holds the name of the target while the target is being run. */
    String MDC_KEY = "groovybase.target";

    /**
     * Name of the target: what it is called in the log, in the state, in the health of the application
     * and in the result of the run. Unique among the targets of one run, and the same at every start.
     */
    String name();

    /**
     * The database of this target itself, not a data source that picks a database by the context of the
     * calling thread. The changelog and the lock of the target are tables in it. The lock is renewed
     * from a thread of its own, which has no context, so it can only reach the target through a data
     * source that needs none.
     *
     * <p>Asked once per run of the target, inside {@link #inContext(Runnable)}.
     */
    DataSource dataSource();

    /**
     * Runs the given work with whatever the application needs to have set up while it works with this
     * target, and takes that down again afterwards: the routing key of the calling thread, a tenant, a
     * lease. The work is everything groovybase does for the target: taking the lock, reading the
     * changelog, running the scripts.
     *
     * <p>An implementation must run the work exactly once, on the calling thread, before it returns. The
     * work does not throw: a target that fails is part of the result of the run. If this method throws,
     * returns without having run the work, or runs it twice, the target has failed.
     *
     * <p>The default runs the work as it is, which is right for an application that needs no such set-up.
     */
    default void inContext(Runnable work) {
        work.run();
    }

    /** A target that needs nothing set up around its run. */
    static MigrationTarget of(String name, DataSource dataSource) {
        return new SimpleMigrationTarget(name, dataSource, Runnable::run);
    }

    /**
     * A target whose run is wrapped by the given function, see {@link #inContext(Runnable)}:
     * {@code MigrationTarget.of(name, dataSource, work -> routing.runWith(name, work))}.
     */
    static MigrationTarget of(String name, DataSource dataSource, Consumer<Runnable> context) {
        return new SimpleMigrationTarget(name, dataSource, context);
    }
}
