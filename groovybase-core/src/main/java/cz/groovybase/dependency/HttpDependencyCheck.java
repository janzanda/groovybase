package cz.groovybase.dependency;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Checks an HTTP endpoint (typically a health endpoint) with a {@code GET} request and compares the
 * response status. Redirects are not followed.
 */
public class HttpDependencyCheck implements DependencyCheck {

    private final String name;

    private final URI uri;

    private final int expectedStatus;

    private final Duration timeout;

    private final RetryPolicy retryPolicy;

    private volatile HttpClient client;

    public HttpDependencyCheck(String name, URI uri, int expectedStatus, Duration timeout, RetryPolicy retryPolicy) {
        if (uri.getScheme() == null || !(uri.getScheme().equalsIgnoreCase("http")
                || uri.getScheme().equalsIgnoreCase("https")) || uri.getHost() == null) {
            throw new IllegalArgumentException("HTTP dependency '" + name + "': '" + uri
                    + "' is not an absolute http(s) URL");
        }
        this.name = name;
        this.uri = uri;
        this.expectedStatus = expectedStatus;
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
        HttpRequest request = HttpRequest.newBuilder(this.uri).timeout(this.timeout).GET().build();
        int status = client().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status == this.expectedStatus) {
            return DependencyStatus.up("HTTP " + status + " from " + this.uri);
        }
        return DependencyStatus.down("HTTP " + status + " from " + this.uri + ", expected " + this.expectedStatus);
    }

    private HttpClient client() {
        HttpClient current = this.client;
        if (current == null) {
            current = HttpClient.newBuilder().connectTimeout(this.timeout)
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            this.client = current;
        }
        return current;
    }
}
