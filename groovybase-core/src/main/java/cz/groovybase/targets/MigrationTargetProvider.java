package cz.groovybase.targets;

import java.util.List;

/**
 * Lists the databases the scripts are run on, for an application that has more than one. With the
 * Spring Boot starter, a bean of this type is all it takes: the scripts are then run once for every
 * target, see {@link MigrationTarget}. An application without such a bean has one database and is run
 * as it always was.
 */
@FunctionalInterface
public interface MigrationTargetProvider {

    /**
     * The targets, in the order in which they are run. Asked once per run, when the dependencies of the
     * run are available and before anything is executed, so the list can depend on what the application
     * knows by then.
     *
     * @return the targets; an empty list means there is nothing to run the scripts on, which is a
     *         successful run that executes nothing
     */
    List<MigrationTarget> targets();
}
