package dev.codespire.http.usage;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What a forge client holds to report its calls: the observer and the account its token belongs to. Reporting never
 * throws, because a request must not fail, wait or change for the sake of a counter.
 */
public final class ForgeApiMeter {

    public static final ForgeApiMeter NONE = new ForgeApiMeter(ForgeApiObserver.NONE, "none");

    private static final System.Logger LOG = System.getLogger(ForgeApiMeter.class.getName());
    /** One warning for the process: a broken counter would otherwise write a line for every request. */
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final int NO_RESPONSE = 0;
    private static final int FORBIDDEN = 403;

    /** One request and its answer, as a client's HTTP call. */
    @FunctionalInterface
    public interface Exchange<T> {
        HttpResponse<T> send() throws IOException, InterruptedException;
    }

    private final ForgeApiObserver observer;
    private final String source;

    public ForgeApiMeter(ForgeApiObserver observer, String source) {
        this.observer = observer == null ? ForgeApiObserver.NONE : observer;
        this.source = source;
    }

    public String source() {
        return source;
    }

    /**
     * Makes the call and reports it: its answer, or that it got none. The call's own result and failure pass through
     * unchanged. A client calls this on {@link #NONE} for a request that is not to its API's own origin.
     */
    public <T> HttpResponse<T> sending(ForgeApiRequest request, Exchange<T> exchange)
            throws IOException, InterruptedException {
        HttpResponse<T> response;
        try {
            response = exchange.send();
        } catch (IOException | InterruptedException noResponse) {
            recordNoResponse(request);
            throw noResponse;
        }
        return counted(request, response);
    }

    /** Reports an answered request and hands the answer back, for a client that sends by itself. */
    public <T> HttpResponse<T> counted(ForgeApiRequest request, HttpResponse<T> response) {
        try {
            Instant now = Instant.now();
            int status = response.statusCode();
            observer.observed(new ForgeApiCall(source, request.method(), GitHubPathTemplate.of(request.path()),
                    status, GitHubLimitHeaders.limited(status, response.headers(), refusalText(response)),
                    GitHubLimitHeaders.snapshot(response.headers(), now).orElse(null),
                    GitHubLimitHeaders.retryAfterSeconds(response.headers()), now));
        } catch (RuntimeException fault) {
            warnOnce(fault);
        }
        return response;
    }

    /** Reports a request that got no response. */
    public void recordNoResponse(ForgeApiRequest request) {
        try {
            observer.observed(new ForgeApiCall(source, request.method(), GitHubPathTemplate.of(request.path()),
                    NO_RESPONSE, false, null, null, Instant.now()));
        } catch (RuntimeException fault) {
            warnOnce(fault);
        }
    }

    /** Only a refused request's text body is read: it may hold the words of a rate limit. */
    private static String refusalText(HttpResponse<?> response) {
        return response.statusCode() == FORBIDDEN && response.body() instanceof String text ? text : "";
    }

    private static void warnOnce(RuntimeException fault) {
        if (WARNED.compareAndSet(false, true)) {
            LOG.log(System.Logger.Level.WARNING,
                    "Forge API usage could not be counted; requests go on uncounted until this is fixed", fault);
        }
    }
}
