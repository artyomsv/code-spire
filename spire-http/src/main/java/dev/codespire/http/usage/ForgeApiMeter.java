package dev.codespire.http.usage;

import java.net.http.HttpHeaders;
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

    private final ForgeApiObserver observer;
    private final String source;

    public ForgeApiMeter(ForgeApiObserver observer, String source) {
        this.observer = observer == null ? ForgeApiObserver.NONE : observer;
        this.source = source;
    }

    public String source() {
        return source;
    }

    /** Reports one answered request. {@code path} is the path below the API root; its query string is dropped. */
    public void record(String method, String path, int status, HttpHeaders headers, String bodySnippet) {
        try {
            Instant now = Instant.now();
            observer.observed(new ForgeApiCall(source, method, GitHubPathTemplate.of(path), status,
                    GitHubLimitHeaders.limited(status, headers, bodySnippet),
                    GitHubLimitHeaders.snapshot(headers, now).orElse(null),
                    GitHubLimitHeaders.retryAfterSeconds(headers), now));
        } catch (RuntimeException fault) {
            warnOnce(fault);
        }
    }

    /** Reports a request that got no response. */
    public void recordNoResponse(String method, String path) {
        try {
            observer.observed(new ForgeApiCall(source, method, GitHubPathTemplate.of(path), NO_RESPONSE, false,
                    null, null, Instant.now()));
        } catch (RuntimeException fault) {
            warnOnce(fault);
        }
    }

    private static void warnOnce(RuntimeException fault) {
        if (WARNED.compareAndSet(false, true)) {
            LOG.log(System.Logger.Level.WARNING,
                    "Forge API usage could not be counted; requests go on uncounted until this is fixed", fault);
        }
    }
}
