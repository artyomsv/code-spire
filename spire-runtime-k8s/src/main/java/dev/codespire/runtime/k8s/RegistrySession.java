package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RegistryCredential;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One describe's requests to the registry: the token it was given, redirects, and one deadline over all of them.
 *
 * <p>A failure names the image and the status, never the reply body.
 */
final class RegistrySession {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private static final int MAX_REDIRECTS = 3;

    private static final int MAX_DOCUMENT_BYTES = 4 * 1024 * 1024;

    private static final int MAX_TOKEN_REPLY_BYTES = 64 * 1024;

    private static final int UNAUTHORIZED = 401;

    private static final int OK = 200;

    private static final String HTTPS = "https";

    /** A registry answer: the body and the digest the registry says it has, or null when it sent none. */
    record Reply(byte[] body, String digestHeader) {
    }

    /** Where a session sends its requests, what it may present, and how long the whole describe may take. */
    record Target(HttpClient http, RegistryCredential credentialOrNull, Duration deadline) {
    }

    private final Target target;

    private final ImageReference image;

    private final long deadlineNanos;

    private String bearer;

    RegistrySession(Target target, ImageReference image) {
        this.target = target;
        this.image = image;
        this.deadlineNanos = System.nanoTime() + target.deadline().toNanos();
    }

    Reply get(String suffix, String accept) throws IOException, InterruptedException {
        URI uri = URI.create(image.scheme() + "://" + image.apiHost() + "/v2/" + image.repository() + "/" + suffix);
        HttpResponse<byte[]> response = send(uri, accept, bearer);
        if (response.statusCode() == UNAUTHORIZED && bearer == null) {
            String challenge = response.headers().firstValue("WWW-Authenticate").orElse("");
            bearer = fetchToken(challenge);
            response = send(uri, accept, bearer);
        }
        response = followRedirects(uri, response, accept);
        if (response.statusCode() != OK) {
            throw new IllegalStateException("The registry answered " + response.statusCode() + " for " + image.named());
        }
        return new Reply(response.body(), response.headers().firstValue("Docker-Content-Digest").orElse(null));
    }

    /** A blob is commonly served from a CDN: the bearer token is for the registry, not for it. */
    private HttpResponse<byte[]> followRedirects(URI first, HttpResponse<byte[]> answer, String accept)
            throws InterruptedException {
        URI current = first;
        HttpResponse<byte[]> response = answer;
        for (int hops = 0; response.statusCode() / 100 == 3 && hops < MAX_REDIRECTS; hops++) {
            String location = response.headers().firstValue("Location").orElse("");
            if (location.isEmpty()) {
                break;
            }
            current = nextHop(current, location);
            response = send(current, accept, null);
        }
        return response;
    }

    /** Each hop resolves against the one before it; a hop from HTTPS to plain HTTP is refused. */
    static URI nextHop(URI current, String location) {
        URI next = current.resolve(location);
        boolean wasSecure = HTTPS.equals(lower(current.getScheme()));
        if (wasSecure && !HTTPS.equals(lower(next.getScheme()))) {
            throw new IllegalStateException("A registry redirect from " + current.getHost()
                    + " leaves HTTPS; it was not followed");
        }
        return next;
    }

    private static String lower(String scheme) {
        return scheme == null ? "" : scheme.toLowerCase(Locale.ROOT);
    }

    private HttpResponse<byte[]> send(URI uri, String accept, String bearerOrNull) throws InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET().header("Accept", accept);
        if (bearerOrNull != null) {
            request.header("Authorization", "Bearer " + bearerOrNull);
        }
        return exchange(request, MAX_DOCUMENT_BYTES);
    }

    private String fetchToken(String challenge) throws IOException, InterruptedException {
        HttpRequest.Builder request = RegistryToken.request(challenge, image, target.credentialOrNull());
        return RegistryToken.read(exchange(request, MAX_TOKEN_REPLY_BYTES), image);
    }

    /** Sends with the time left of the describe's deadline; a body over the limit fails without being read on. */
    private HttpResponse<byte[]> exchange(HttpRequest.Builder request, int limit) throws InterruptedException {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            throw new IllegalStateException(timedOut());
        }
        CompletableFuture<HttpResponse<byte[]>> pending = target.http().sendAsync(
                request.timeout(Duration.ofNanos(Math.min(remaining, REQUEST_TIMEOUT.toNanos()))).build(),
                info -> new BoundedBody(limit));
        try {
            return pending.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new IllegalStateException(timedOut(), e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof BoundedBody.TooLarge) {
                throw new IllegalStateException("A registry answer for " + image.named() + " is larger than "
                        + limit + " bytes");
            }
            throw new IllegalStateException("Cannot read image " + image.named() + " from its registry ("
                    + e.getCause().getClass().getSimpleName() + ")", e);
        }
    }

    private String timedOut() {
        return "Reading image " + image.named() + " from its registry took longer than " + target.deadline();
    }
}
