package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.ScmApiException;

/**
 * The forge refused the review for a limit of its own, so this try left no review there. Apart from every other posting
 * failure, because a later round may then post without a second copy of the review.
 */
final class ReviewPostRefused extends RuntimeException {

    private final Integer retryAfterSeconds;

    ReviewPostRefused(RuntimeException refusal) {
        super(refusal.getMessage(), refusal);
        this.retryAfterSeconds = WorkerFailures.unwrap(refusal) instanceof ScmApiException api
                ? api.retryAfterSeconds() : null;
    }

    /** How long the forge asked to wait, or null. */
    Integer retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
