package dev.codespire.http;

import dev.codespire.http.usage.GitHubLimitHeaders;

import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * The mark the shared transport leaves on an adapter's own exception when the server refused a request for its rate
 * limit, with the time the server takes requests again.
 *
 * <p>It is a suppressed exception and not a new exception type, because every adapter keeps its own type and its callers
 * catch that type. It carries no header, path or body.
 */
public final class HttpRateLimit extends RuntimeException {

    /** What a refusal that named no time costs: the least wait the forges ask for. */
    static final long UNNAMED_WAIT_SECONDS = 60;
    private static final int MAX_CAUSES = 10;

    private final Instant until;

    private HttpRateLimit(Instant until) {
        super("Refused by a rate limit", null, false, false);
        this.until = until;
    }

    /** Marks {@code failure} when this response, read now, was a rate-limit refusal; returns it either way. */
    public static <E extends RuntimeException> E mark(E failure, HttpResponse<String> response) {
        return mark(failure, new Refusal(response.statusCode(), response.headers(), response.body(), Instant.now()));
    }

    static <E extends RuntimeException> E mark(E failure, Refusal refusal) {
        if (GitHubLimitHeaders.limited(refusal.status(), refusal.headers(), refusal.body())) {
            failure.addSuppressed(new HttpRateLimit(until(refusal.headers(), refusal.at())));
        }
        return failure;
    }

    /**
     * The Retry-After wait in seconds, rounded up, for an adapter whose exception carries seconds. It reads both forms, as
     * the shared transport does. Null when the header is absent or is neither.
     */
    public static Integer retryAfterSeconds(HttpHeaders headers, Instant now) {
        return GitHubLimitHeaders.retryAt(headers, now)
                .map(at -> (int) Math.clamp(Duration.between(now, at).plusNanos(999_999_999).toSeconds(), 0L, Integer.MAX_VALUE))
                .orElse(null);
    }

    /** One response that was not a success, and when it was read. */
    record Refusal(int status, HttpHeaders headers, String body, Instant at) {
    }

    /** When the server that refused this request takes requests again; empty when a rate limit was not the reason. */
    public static Optional<Instant> until(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSES; depth++) {
            for (Throwable mark : current.getSuppressed()) {
                if (mark instanceof HttpRateLimit limit) {
                    return Optional.of(limit.until);
                }
            }
            current = current.getCause();
        }
        return Optional.empty();
    }

    /**
     * The later of the named wait and any spent window reset, defaulting to a minute. A window that still has
     * requests left says nothing about a secondary limit, so its reset is not used.
     */
    private static Instant until(HttpHeaders headers, Instant now) {
        Optional<Instant> named = GitHubLimitHeaders.retryAt(headers, now);
        for (String prefix : new String[] {"x-ratelimit-", "ratelimit-"}) {
            boolean isSpent = headers.firstValue(prefix + "remaining").map(String::strip).map("0"::equals).orElse(false);
            Long reset = headers.firstValue(prefix + "reset").map(HttpRateLimit::epochSecond).orElse(null);
            if (isSpent && reset != null) {
                Instant at = Instant.ofEpochSecond(reset);
                if (named.isEmpty() || at.isAfter(named.get())) named = Optional.of(at);
            }
        }
        return named.orElseGet(() -> now.plusSeconds(UNNAMED_WAIT_SECONDS));
    }

    /** Null for a value that is not a plausible epoch second, for example a date text or a count of seconds. */
    private static Long epochSecond(String raw) {
        String value = raw.strip();
        return value.matches("[0-9]{10,11}") ? Long.valueOf(value) : null;
    }
}
