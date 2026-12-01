package cz.groovybase.mongodb;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assumptions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.MongoDBContainer;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;

/**
 * MongoDB servers the store is verified against: a replica set (what Testcontainers starts) and a
 * standalone server (what a plain {@code docker run mongo} gives a developer). Both are started once
 * per JVM and removed when it exits; the tests are skipped without Docker.
 */
final class MongoTestDatabases {

    static final String IMAGE = "mongo:8.0";

    private static final AtomicInteger COUNTER = new AtomicInteger();

    private static MongoClient replicaSet;

    private static MongoClient standalone;

    private MongoTestDatabases() {
    }

    /** A fresh database on the replica set. */
    static synchronized MongoDatabase replicaSet() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        if (replicaSet == null) {
            MongoDBContainer container = new MongoDBContainer(IMAGE);
            container.start();
            replicaSet = MongoClients.create(container.getConnectionString());
        }
        return replicaSet.getDatabase("test" + COUNTER.incrementAndGet());
    }

    /** A fresh database on the standalone server. */
    static synchronized MongoDatabase standalone() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        if (standalone == null) {
            GenericContainer<?> container = new GenericContainer<>(IMAGE).withExposedPorts(27017)
                    .waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1));
            container.start();
            standalone = MongoClients.create("mongodb://" + container.getHost() + ":" + container.getMappedPort(27017));
        }
        return standalone.getDatabase("test" + COUNTER.incrementAndGet());
    }
}
