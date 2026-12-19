package dev.codespire.http.usage;

import java.time.Instant;
import java.util.List;

/** What one service instance counted between two drains. */
public record ForgeApiWindow(Instant start, Instant end, List<Count> counts, List<Limit> limits,
                             List<Refusal> refusals) {

    public record Count(String source, String method, String pathTemplate, String statusClass, long calls,
                        long limitedCalls) {
    }

    public record Limit(String source, LimitSnapshot snapshot) {
    }

    /** The newest refusal of one bucket; the resource is {@code unknown} for a secondary limit. */
    public record Refusal(String source, String resource, Instant refusedAt, Integer retryAfterSeconds,
                          Instant resetAt) {
    }

    public ForgeApiWindow {
        counts = List.copyOf(counts);
        limits = List.copyOf(limits);
        refusals = List.copyOf(refusals);
    }

    public boolean isEmpty() {
        return counts.isEmpty() && limits.isEmpty() && refusals.isEmpty();
    }
}
