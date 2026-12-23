package dev.codespire.publisher;

import java.io.FileNotFoundException;
import java.net.Authenticator;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLException;

/**
 * One request to a signed link, with one time limit for all of it. It follows no redirect and tries nothing twice. It goes
 * where {@link StoreRoute} allows, and else uses this process's own proxy, credentials and trusted certificates
 * ({@link CorporateTransport}).
 */
final class StoreTransfer implements AutoCloseable {

    private static final int OK = 200;
    private static final int UNAUTHORIZED = 401;
    private static final int FORBIDDEN = 403;
    private static final int NOT_FOUND = 404;

    static {
        // For the name that a link was signed for, when the connection is made to a checked address. The client reads this
        // once, so it is set before the first one is made.
        System.setProperty("jdk.httpclient.allowRestrictedHeaders", "host");
    }

    private final StoreRoute.Hop hop;

    private final HttpClient client;

    /** @throws StoreUnavailableException when the link leads to an address that must not be called */
    StoreTransfer(URI link) throws StoreUnavailableException {
        this(link, StoreRoute.ofThisProcess());
    }

    StoreTransfer(URI link, StoreRoute route) throws StoreUnavailableException {
        hop = route.to(link);
        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER);
        Authenticator proxy = Authenticator.getDefault();
        if (hop.isDirect()) {
            builder.proxy(HttpClient.Builder.NO_PROXY);
        } else if (proxy != null) {
            builder.authenticator(proxy);
        }
        client = builder.build();
    }

    private HttpRequest.Builder request() {
        HttpRequest.Builder request = HttpRequest.newBuilder(hop.target());
        return hop.hostHeader() == null ? request : request.header("Host", hop.hostHeader());
    }

    /** Writes the file as the object. A file has a known length, which the store asks for. */
    void put(Path file, StoreBudget budget) throws StoreUnavailableException {
        HttpResponse<Void> answer;
        try {
            HttpRequest request = request().PUT(HttpRequest.BodyPublishers.ofFile(file)).build();
            answer = sent(request, HttpResponse.BodyHandlers.discarding(), budget.left());
        } catch (FileNotFoundException gone) {
            throw new StoreUnavailableException(StoreUnavailableException.NOT_WRITTEN);
        }
        if (answer.statusCode() != OK) {
            throw new StoreUnavailableException(whyOf(answer.statusCode()));
        }
    }

    /** Where an object goes and how long it may be. */
    record Target(Path file, long maxBytes) {
    }

    /**
     * Reads the object into the target's file, which must not exist.
     *
     * @return false only when the store answered that there is no such object
     */
    boolean get(Target target, StoreBudget budget) throws StoreUnavailableException {
        HttpRequest request = request().GET().build();
        HttpResponse<Path> answer = sent(request, head -> isWanted(head, target)
                ? BodySubscribers.ofFile(target.file()) : BodySubscribers.replacing(null), budget.left());
        if (answer.statusCode() == NOT_FOUND) {
            return false;
        }
        if (answer.statusCode() != OK) {
            throw new StoreUnavailableException(whyOf(answer.statusCode()));
        }
        // The client itself fails when fewer bytes came than the answer named.
        if (answer.body() == null) {
            throw new StoreUnavailableException(StoreUnavailableException.WRONG_SIZE);
        }
        return true;
    }

    /** The size must be named: without it a cut answer looks whole. */
    private static boolean isWanted(HttpResponse.ResponseInfo head, Target target) {
        if (head.statusCode() != OK) {
            return false;
        }
        try {
            long length = head.headers().firstValueAsLong("Content-Length").orElse(-1);
            return length >= 0 && length <= target.maxBytes();
        } catch (NumberFormatException notANumber) {
            return false;
        }
    }

    private <T> HttpResponse<T> sent(HttpRequest request, HttpResponse.BodyHandler<T> handler, Duration limit)
            throws StoreUnavailableException {
        CompletableFuture<HttpResponse<T>> answer = client.sendAsync(request, handler);
        try {
            return answer.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException late) {
            answer.cancel(true);
            throw new StoreUnavailableException(StoreUnavailableException.NO_TIME);
        } catch (InterruptedException stopped) {
            answer.cancel(true);
            Thread.currentThread().interrupt();
            throw new StoreUnavailableException(StoreUnavailableException.OTHER);
        } catch (ExecutionException failed) {
            throw new StoreUnavailableException(failed.getCause() instanceof SSLException
                    ? StoreUnavailableException.TLS : StoreUnavailableException.UNREACHABLE);
        }
    }

    private static String whyOf(int status) {
        return switch (status) {
            case UNAUTHORIZED, FORBIDDEN -> StoreUnavailableException.ACCESS_DENIED;
            case NOT_FOUND -> StoreUnavailableException.NOT_FOUND;
            default -> StoreUnavailableException.OTHER;
        };
    }

    /** At once: the ordinary close waits for a request that hangs. */
    @Override
    public void close() {
        client.shutdownNow();
        hop.end();
    }
}
