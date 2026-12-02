package cz.groovybase.jdbc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.ClassUtils;

import cz.groovybase.GroovyBaseException;
import cz.groovybase.Internal;

/**
 * A private embedded database in a local file, for applications that have no database of their own.
 * It holds nothing but the changelog and the lock of groovybase.
 *
 * <p>The file belongs to one machine. Instances on other machines do not see it, so each of them runs
 * the scripts on its own, and an instance that loses the file (a container without a volume) runs all
 * of them again.
 */
@Internal
public final class LocalDatabase {

    /** Base name of the database file inside the directory. */
    public static final String FILE_NAME = "groovybase";

    private LocalDatabase() {
    }

    /** The embedded databases that can back the local store. Their drivers are not dependencies of groovybase. */
    public enum Engine {

        /** H2 in embedded mode. One process at a time can open the file. */
        H2("org.h2.Driver", "com.h2database:h2", FILE_NAME + ".mv.db"),

        /** SQLite. Several processes on one machine can share the file. */
        SQLITE("org.sqlite.JDBC", "org.xerial:sqlite-jdbc", FILE_NAME + ".sqlite");

        private final String driverClassName;

        private final String artifact;

        private final String fileName;

        Engine(String driverClassName, String artifact, String fileName) {
            this.driverClassName = driverClassName;
            this.artifact = artifact;
            this.fileName = fileName;
        }

        /** Class name of the JDBC driver. */
        public String driverClassName() {
            return this.driverClassName;
        }

        /** Maven coordinates ({@code groupId:artifactId}) of the JDBC driver. */
        public String artifact() {
            return this.artifact;
        }

        /** Whether the JDBC driver of this engine can be loaded. */
        public boolean isAvailable(ClassLoader classLoader) {
            return ClassUtils.isPresent(this.driverClassName, classLoader);
        }
    }

    /**
     * The engine whose JDBC driver is on the class path: H2 if present, otherwise SQLite.
     *
     * @return the engine, or {@code null} if neither driver is available
     */
    public static Engine detect(ClassLoader classLoader) {
        for (Engine engine : Engine.values()) {
            if (engine.isAvailable(classLoader)) {
                return engine;
            }
        }
        return null;
    }

    /** The database file of the engine in the given directory. */
    public static Path file(Engine engine, Path directory) {
        return directory.toAbsolutePath().normalize().resolve(engine.fileName);
    }

    /**
     * A data source for the database in the given directory. The directory is created if it does not
     * exist; the database file is created on the first connection.
     *
     * @throws GroovyBaseException if the directory cannot be created or its path cannot be used in a JDBC URL
     */
    public static DataSource open(Engine engine, Path directory) {
        Path absolute = directory.toAbsolutePath().normalize();
        try {
            Files.createDirectories(absolute);
        }
        catch (IOException ex) {
            throw new GroovyBaseException("Cannot create the directory of the local groovybase store: " + absolute, ex);
        }
        String path = absolute.toString().replace('\\', '/');
        if (path.contains(";") || path.contains("?")) {
            throw new GroovyBaseException("The directory of the local groovybase store must not contain ';' or '?': "
                    + absolute);
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName(engine.driverClassName);
        switch (engine) {
            case H2 -> {
                // Stays open for a moment after the last connection is closed, so that a run does not open
                // and close the file for every statement. No trace file: H2 would write the failed
                // statement that checks whether a table exists into a groovybase.trace.db next to the data.
                dataSource.setUrl("jdbc:h2:file:" + path + "/" + FILE_NAME + ";DB_CLOSE_DELAY=5;TRACE_LEVEL_FILE=0");
                dataSource.setUsername("sa");
                dataSource.setPassword("");
            }
            case SQLITE -> dataSource.setUrl("jdbc:sqlite:" + path + "/" + engine.fileName);
        }
        return dataSource;
    }
}
