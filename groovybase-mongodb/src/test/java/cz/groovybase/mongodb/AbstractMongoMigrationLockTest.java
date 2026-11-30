package cz.groovybase.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.assertj.core.data.Offset;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import cz.groovybase.lock.LockHandle;
import cz.groovybase.lock.LockTimeoutException;

/** The same scenarios the JDBC lock is tested with. */
@Timeout(120)
abstract class AbstractMongoMigrationLockTest {

    private static final String COLLECTION = "GB_LOCK";

    private static final Duration LONG_TTL = Duration.ofSeconds(30);

    private static final Duration NEVER = Duration.ofHours(1);

    private static final Duration POLL = Duration.ofMillis(20);

    private MongoDatabase database;

    private MongoCollection<Document> documents;

    protected abstract MongoDatabase database();

    @BeforeEach
    void setUp() {
        this.database = database();
        this.documents = this.database.getCollection(COLLECTION);
    }

    private MongoMigrationLock lock(String owner, Duration ttl, Duration heartbeat) {
        return new MongoMigrationLock(this.database, COLLECTION, owner, ttl, heartbeat, POLL);
    }

    private Document document() {
        return this.documents.find().first();
    }

    private String lockedBy() {
        return document().getString("lockedBy");
    }

    @Test
    void createsCollectionWithSingleFreeDocument() {
        lock("a", LONG_TTL, NEVER).ensureDocument();
        lock("b", LONG_TTL, NEVER).ensureDocument();

        assertThat(this.documents.countDocuments()).isEqualTo(1);
        assertThat(lockedBy()).isNull();
    }

    @Test
    void acquireMarksTheDocumentAndReleaseFreesIt() {
        LockHandle handle = lock("instance-a", LONG_TTL, NEVER).acquire(Duration.ofSeconds(5));

        assertThat(handle.isValid()).isTrue();
        assertThat(lockedBy()).isEqualTo("instance-a");
        Date lockedAt = document().getDate("lockedAt");
        Date expiresAt = document().getDate("expiresAt");
        assertThat(expiresAt.getTime() - lockedAt.getTime()).isEqualTo(LONG_TTL.toMillis());
        assertThat(lockedAt.getTime()).isCloseTo(System.currentTimeMillis(), Offset.offset(60_000L));

        handle.close();

        assertThat(handle.isValid()).isFalse();
        assertThat(lockedBy()).isNull();
        handle.close();
    }

    @Test
    void secondInstanceTimesOutWhileTheLockIsHeld() {
        try (LockHandle held = lock("instance-a", LONG_TTL, NEVER).acquire(Duration.ofSeconds(5))) {
            long started = System.nanoTime();

            assertThatExceptionOfType(LockTimeoutException.class)
                    .isThrownBy(() -> lock("instance-b", LONG_TTL, NEVER).acquire(Duration.ofMillis(300)))
                    .withMessageContaining("instance-a").withMessageContaining(COLLECTION);

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(300));
            assertThat(held.isValid()).isTrue();
            assertThat(lockedBy()).isEqualTo("instance-a");
        }
    }

    @Test
    void secondInstanceGetsTheLockOnceItIsReleased() throws Exception {
        LockHandle first = lock("instance-a", LONG_TTL, NEVER).acquire(Duration.ofSeconds(5));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<LockHandle> waiting = pool
                    .submit(() -> lock("instance-b", LONG_TTL, NEVER).acquire(Duration.ofSeconds(20)));
            Thread.sleep(200);
            assertThat(waiting.isDone()).isFalse();

            first.close();

            try (LockHandle second = waiting.get()) {
                assertThat(second.isValid()).isTrue();
                assertThat(lockedBy()).isEqualTo("instance-b");
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    @Test
    void lockThatIsNotRenewedExpiresAndIsTakenOver() {
        // heartbeat effectively disabled: simulates an instance that died while holding the lock
        LockHandle dead = lock("dead-instance", Duration.ofMillis(400), NEVER).acquire(Duration.ofSeconds(5));

        try (LockHandle successor = lock("instance-b", LONG_TTL, NEVER).acquire(Duration.ofSeconds(20))) {
            assertThat(successor.isValid()).isTrue();
            assertThat(lockedBy()).isEqualTo("instance-b");
            assertThat(dead.isValid()).isFalse();

            // a late release by the previous owner must not free the successor's lock
            dead.close();
            assertThat(lockedBy()).isEqualTo("instance-b");
        }
    }

    @Test
    void heartbeatKeepsTheLockBeyondItsTimeToLive() throws Exception {
        Duration ttl = Duration.ofMillis(600);
        try (LockHandle held = lock("instance-a", ttl, Duration.ofMillis(100)).acquire(Duration.ofSeconds(5))) {
            Thread.sleep(1500);

            assertThat(held.isValid()).isTrue();
            assertThatExceptionOfType(LockTimeoutException.class)
                    .isThrownBy(() -> lock("instance-b", LONG_TTL, NEVER).acquire(Duration.ofMillis(300)));
            assertThat(lockedBy()).isEqualTo("instance-a");
        }
    }

    @Test
    void holderNoticesThatTheLockWasTakenOver() throws Exception {
        try (LockHandle held = lock("instance-a", LONG_TTL, Duration.ofMillis(50)).acquire(Duration.ofSeconds(5))) {
            this.documents.updateOne(Filters.eq("_id", 1), Updates.set("lockedBy", "intruder"));

            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (held.isValid() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(held.isValid()).isFalse();
        }
        // closing a lost lock leaves the new owner's document alone
        assertThat(lockedBy()).isEqualTo("intruder");
    }

    @Test
    void onlyOneOfManyConcurrentInstancesHoldsTheLock() throws Exception {
        int instances = 6;
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        AtomicInteger entered = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(instances);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < instances; i++) {
                String owner = "instance-" + i;
                tasks.add(() -> {
                    try (LockHandle handle = lock(owner, LONG_TTL, NEVER).acquire(Duration.ofSeconds(40))) {
                        maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
                        entered.incrementAndGet();
                        Thread.sleep(40);
                        inside.decrementAndGet();
                    }
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        }
        finally {
            pool.shutdownNow();
        }
        assertThat(entered).hasValue(instances);
        assertThat(maxInside).hasValue(1);
        assertThat(lockedBy()).isNull();
    }
}
