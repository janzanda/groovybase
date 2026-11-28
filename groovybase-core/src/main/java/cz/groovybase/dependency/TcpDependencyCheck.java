package cz.groovybase.dependency;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;

/**
 * Checks that a TCP port accepts connections.
 */
public class TcpDependencyCheck implements DependencyCheck {

    private final String name;

    private final String host;

    private final int port;

    private final Duration timeout;

    private final RetryPolicy retryPolicy;

    public TcpDependencyCheck(String name, String host, int port, Duration timeout, RetryPolicy retryPolicy) {
        if (host == null || host.isBlank() || port < 1 || port > 65535) {
            throw new IllegalArgumentException("TCP dependency '" + name + "': invalid address " + host + ":" + port);
        }
        this.name = name;
        this.host = host;
        this.port = port;
        this.timeout = timeout;
        this.retryPolicy = retryPolicy;
    }

    @Override
    public String name() {
        return this.name;
    }

    @Override
    public RetryPolicy retryPolicy() {
        return this.retryPolicy;
    }

    @Override
    public DependencyStatus check() throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(this.host, this.port), (int) this.timeout.toMillis());
            return DependencyStatus.up(this.host + ":" + this.port + " accepts connections");
        }
    }
}
