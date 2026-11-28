package cz.groovybase.dependency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sun.net.httpserver.HttpServer;

@Timeout(30)
class NetworkDependencyCheckTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private HttpServer server;

    private final AtomicInteger status = new AtomicInteger(200);

    private final AtomicInteger requests = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.server.createContext("/health", exchange -> {
            this.requests.incrementAndGet();
            exchange.sendResponseHeaders(this.status.get(), -1);
            exchange.close();
        });
        this.server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/health");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        this.server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(3000);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        this.server.start();
    }

    @AfterEach
    void stopServer() {
        this.server.stop(0);
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + this.server.getAddress().getPort() + path);
    }

    private HttpDependencyCheck http(String path, int expectedStatus, Duration timeout) {
        return new HttpDependencyCheck("svc", uri(path), expectedStatus, timeout, RetryPolicy.DEFAULT);
    }

    @Test
    void httpEndpointWithExpectedStatusIsAvailable() throws Exception {
        DependencyStatus result = http("/health", 200, TIMEOUT).check();

        assertThat(result.available()).isTrue();
        assertThat(result.detail()).contains("HTTP 200");
        assertThat(this.requests).hasValue(1);
    }

    @Test
    void httpEndpointWithOtherStatusIsNotAvailable() throws Exception {
        this.status.set(503);

        DependencyStatus result = http("/health", 200, TIMEOUT).check();

        assertThat(result.available()).isFalse();
        assertThat(result.detail()).contains("HTTP 503").contains("expected 200");
    }

    @Test
    void expectedStatusIsConfigurable() throws Exception {
        this.status.set(204);

        assertThat(http("/health", 204, TIMEOUT).check().available()).isTrue();
        assertThat(http("/health", 200, TIMEOUT).check().available()).isFalse();
    }

    @Test
    void redirectIsNotFollowed() throws Exception {
        assertThat(http("/redirect", 200, TIMEOUT).check().available()).isFalse();
        assertThat(http("/redirect", 302, TIMEOUT).check().available()).isTrue();
        assertThat(this.requests).hasValue(0);
    }

    @Test
    void slowHttpEndpointFailsAfterTheTimeout() {
        long started = System.nanoTime();

        assertThatThrownBy(() -> http("/slow", 200, Duration.ofMillis(300)).check())
                .isInstanceOf(IOException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(2500));
    }

    @Test
    void httpEndpointThatRefusesConnectionsFails() throws Exception {
        int closedPort = freePort();

        assertThatThrownBy(() -> new HttpDependencyCheck("svc", URI.create("http://127.0.0.1:" + closedPort + "/"),
                200, TIMEOUT, RetryPolicy.DEFAULT).check()).isInstanceOf(IOException.class);
    }

    @Test
    void httpUrlMustBeAbsolute() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> new HttpDependencyCheck("svc", URI.create("/health"), 200, TIMEOUT, RetryPolicy.DEFAULT));
        assertThatIllegalArgumentException().isThrownBy(() -> new HttpDependencyCheck("svc",
                URI.create("ftp://example.org/health"), 200, TIMEOUT, RetryPolicy.DEFAULT));
    }

    @Test
    void openTcpPortIsAvailable() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            DependencyStatus result = new TcpDependencyCheck("broker", "127.0.0.1", socket.getLocalPort(), TIMEOUT,
                    RetryPolicy.DEFAULT).check();

            assertThat(result.available()).isTrue();
        }
    }

    @Test
    void closedTcpPortFails() throws Exception {
        int closedPort = freePort();

        assertThatThrownBy(
                () -> new TcpDependencyCheck("broker", "127.0.0.1", closedPort, TIMEOUT, RetryPolicy.DEFAULT).check())
                .isInstanceOf(IOException.class);
    }

    @Test
    void unknownHostFails() {
        assertThatThrownBy(() -> new TcpDependencyCheck("broker", "no-such-host.invalid", 5672, TIMEOUT,
                RetryPolicy.DEFAULT).check()).isInstanceOf(IOException.class);
    }

    @Test
    void tcpAddressIsValidated() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new TcpDependencyCheck("broker", "", 5672, TIMEOUT, RetryPolicy.DEFAULT));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new TcpDependencyCheck("broker", "localhost", 0, TIMEOUT, RetryPolicy.DEFAULT));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new TcpDependencyCheck("broker", "localhost", 70000, TIMEOUT, RetryPolicy.DEFAULT));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
