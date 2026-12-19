package dev.codespire.http.usage;

import java.time.Instant;

/** What one response said about one rate-limit bucket of the account that sent the request. */
public record LimitSnapshot(String resource, long limit, long remaining, long used, Instant resetAt,
                            Instant observedAt) {
}
