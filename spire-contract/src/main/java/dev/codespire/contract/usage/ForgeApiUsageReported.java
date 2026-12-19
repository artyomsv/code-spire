package dev.codespire.contract.usage;

import java.time.Instant;
import java.util.List;

/**
 * What one service instance counted of its forge API requests in one window, published on
 * {@code cs.forge-api-usage} with no key: it belongs to no review, and no order matters. It names no repository, branch
 * or person and holds no token: a path is a template and a source is an API host with the forge's own user id.
 *
 * <p>The receiver stores a count under (instance, window start, source, method, template, status class) and keeps
 * the larger value of the row, so a message delivered twice counts once and a window sent again wins in any order. A limit is the forge's own number for the whole account, so the
 * newest {@code observedAt} wins and limits are never added up.
 *
 * @param instanceId  the service name and a UUID made when the process started
 * @param counts      requests by type; never null
 * @param limits      the newest limit bucket each source reported in the window; never null
 * @param refusals    the newest refusal for a limit per source and bucket; never null
 */
public record ForgeApiUsageReported(String instanceId, Instant windowStart, Instant windowEnd, List<Count> counts,
                                    List<Limit> limits, List<Refusal> refusals) {

    /** @param statusClass {@code 2xx}, {@code 3xx}, {@code 4xx}, {@code 5xx}, or {@code none} for no response */
    public record Count(String source, String method, String pathTemplate, String statusClass, long calls,
                        long limitedCalls) {
    }

    public record Limit(String source, String resource, long limit, long remaining, long used, Instant resetAt,
                        Instant observedAt) {
    }

    /**
     * @param resource          the spent bucket, or {@code unknown} for a secondary limit
     * @param retryAfterSeconds the forge's Retry-After, null when it sent none
     * @param resetAt           the spent bucket's reset time, null for a secondary limit
     */
    public record Refusal(String source, String resource, Instant refusedAt, Integer retryAfterSeconds,
                          Instant resetAt) {
    }

    public ForgeApiUsageReported {
        counts = counts == null ? List.of() : List.copyOf(counts);
        limits = limits == null ? List.of() : List.copyOf(limits);
        refusals = refusals == null ? List.of() : List.copyOf(refusals);
    }
}
