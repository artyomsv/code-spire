package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ImageReadFailure;
import dev.codespire.runtime.ImageReadFailure.Category;
import dev.codespire.runtime.RegistryCredential;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * One describe's requests to the registry: the token it was given, redirects, and one deadline over all of them.
 *
 * <p>Failures carry only a category and any HTTP status.
 */
final class RegistrySession {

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
    record Target(RegistryExchange.Sender sender, RegistryCredential credentialOrNull, Duration deadline,
            RegistryExchange.Time time) {
    }

    private final Target target;

    private final ImageReference image;

    private final RegistryExchange exchange;

    private String bearer;

    RegistrySession(Target target, ImageReference image) {
        this.target = target;
        this.image = image;
        this.exchange = new RegistryExchange(target.sender(), target.time(), target.deadline());
    }

    enum Document {
        REQUESTED_MANIFEST, DEPENDENCY
    }

    Reply get(String suffix, String accept, Document document) throws InterruptedException {
        URI uri = URI.create(image.scheme() + "://" + image.apiHost() + "/v2/" + image.repository() + "/" + suffix);
        HttpResponse<byte[]> response = send(uri, accept, bearer);
        if (response.statusCode() == UNAUTHORIZED && bearer == null) {
            String challenge = response.headers().firstValue("WWW-Authenticate").orElse("");
            bearer = fetchToken(challenge);
            response = send(uri, accept, bearer);
        }
        // Only a direct answer for the original manifest establishes absence.
        if (response.statusCode() == 404 && document == Document.REQUESTED_MANIFEST) {
            throw new ImageReadFailure(Category.NOT_FOUND, response.statusCode());
        }
        response = followRedirects(uri, response, accept);
        if (response.statusCode() != OK) {
            throw httpFailure(response.statusCode());
        }
        return new Reply(response.body(), response.headers().firstValue("Docker-Content-Digest").orElse(null));
    }

    static ImageReadFailure httpFailure(int status) {
        Category category = switch (status) {
            case UNAUTHORIZED, 403 -> Category.ACCESS;
            default -> status / 100 == 3 ? Category.REDIRECT : Category.HTTP;
        };
        return new ImageReadFailure(category, status);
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
            current = nextHop(current, location, response.statusCode());
            response = send(current, accept, null);
        }
        return response;
    }

    /** Each hop resolves against the one before it; a hop from HTTPS to plain HTTP is refused. */
    static URI nextHop(URI current, String location, int status) {
        URI next;
        try {
            next = current.resolve(location);
        } catch (IllegalArgumentException e) {
            throw new ImageReadFailure(Category.REDIRECT, status);
        }
        boolean secure = HTTPS.equalsIgnoreCase(next.getScheme());
        boolean staysHttp = "http".equalsIgnoreCase(current.getScheme()) && "http".equalsIgnoreCase(next.getScheme());
        if (next.getHost() == null || !(secure || staysHttp)) {
            throw new ImageReadFailure(Category.REDIRECT, status);
        }
        return next;
    }

    private HttpResponse<byte[]> send(URI uri, String accept, String bearerOrNull) throws InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET().header("Accept", accept);
        if (bearerOrNull != null) {
            try {
                request.header("Authorization", "Bearer " + bearerOrNull);
            } catch (IllegalArgumentException e) {
                throw new ImageReadFailure(Category.INVALID_DATA, OK);
            }
        }
        return exchange.send(request, MAX_DOCUMENT_BYTES);
    }

    private String fetchToken(String challenge) throws InterruptedException {
        HttpRequest.Builder request = RegistryToken.request(challenge, image, target.credentialOrNull());
        return RegistryToken.read(exchange.send(request, MAX_TOKEN_REPLY_BYTES));
    }
}
