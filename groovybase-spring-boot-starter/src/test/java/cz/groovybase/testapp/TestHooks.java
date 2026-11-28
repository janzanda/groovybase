package cz.groovybase.testapp;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Lets test scripts talk to the test that started the application, also while
 * {@code SpringApplication.run} has not returned yet. A script finds its instance with
 * {@code TestHooks.forId(env.getProperty('test.id'))}.
 */
public final class TestHooks {

    private static final Map<String, TestHooks> INSTANCES = new ConcurrentHashMap<>();

    private final List<String> events = new CopyOnWriteArrayList<>();

    private final Map<String, CountDownLatch> latches = new ConcurrentHashMap<>();

    private final Map<String, Object> exposed = new ConcurrentHashMap<>();

    public static TestHooks forId(String id) {
        return INSTANCES.computeIfAbsent(id, key -> new TestHooks());
    }

    public void record(Object event) {
        this.events.add(String.valueOf(event));
    }

    public List<String> events() {
        return this.events;
    }

    /** Publishes an object of the application (for example a bean) to the test. */
    public void expose(String name, Object value) {
        this.exposed.put(name, value);
    }

    /** An object published with {@link #expose(String, Object)}, or {@code null} if there is none yet. */
    @SuppressWarnings("unchecked")
    public <T> T exposed(String name) {
        return (T) this.exposed.get(name);
    }

    /** Releases everyone waiting in {@link #await(String)} for this name, now or later. */
    public void signal(String name) {
        latch(name).countDown();
    }

    /** Waits until {@link #signal(String)} is called for this name. */
    public void await(String name) throws InterruptedException {
        if (!latch(name).await(60, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Nobody signalled '" + name + "' within 60 s");
        }
    }

    private CountDownLatch latch(String name) {
        return this.latches.computeIfAbsent(name, key -> new CountDownLatch(1));
    }
}
