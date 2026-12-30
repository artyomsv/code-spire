package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.http.HttpRateLimit;

import java.time.Duration;
import java.time.Instant;

/**
 * The forge refused the review for a limit of its own, so this try left no review there. Apart from every other posting
 * failure, because a later round may then post without a second copy of the review.
 */
final class ReviewPostRefused extends RuntimeException {

    private final Integer retryAfterSeconds;

    ReviewPostRefused(RuntimeException refusal) {
        super(refusal.getMessage(), refusal);
        this.retryAfterSeconds = delay(refusal);
    }

    static Integer delay(Throwable failure) {
        Integer transport = HttpRateLimit.until(failure).map(ReviewPostRefused::secondsTo).orElse(null);
        for (Throwable t = failure; t != null && t.getCause() != t; t = t.getCause()) {
            if (t instanceof ScmApiException api && api.isRateLimited() && api.retryAfterSeconds() != null) {
                return transport == null ? api.retryAfterSeconds() : Math.max(transport, api.retryAfterSeconds());
            }
        }
        return transport;
    }

    /** Rounded up; a time that has passed is no wait. */
    private static Integer secondsTo(Instant until) {
        return (int) Math.clamp(Duration.between(Instant.now(), until).plusNanos(999_999_999).toSeconds(), 0L, Integer.MAX_VALUE);
    }

    /** How long the forge asked to wait: a number of seconds, a date, or the reset of a spent window. Null when unknown. */
    Integer retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
