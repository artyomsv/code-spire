package dev.codespire.worker.pipeline;

import java.util.Optional;

/**
 * One agent's claim across the orchestrator's attempts (review agents 2b, review of PR #502). The claim row records the
 * attempt that owns it ({@link CommentIdempotencyStore#claimLeased}). An attempt that fails keeps its outcome on the
 * claim, {@code FAILED|<attempt>|<retryable>|<reason>}, instead of freeing it, so a second copy of the same command
 * replays that failure and pays for nothing, even after a failure marked not retryable. Only the next attempt, which the
 * orchestrator dispatches by its own retry rule and spend gate, takes the claim over; an older attempt never does, and
 * a stored answer is never taken over. The reasons are fixed categories, so the marker holds no source and no secret.
 */
final class AgentClaims {

    static final String FAILED_PREFIX = "FAILED|";

    /**
     * Why an attempt whose owner died mid-call failed: its request may have been accepted, so its copy after the lease
     * makes no other (review of PR #502). Not retryable: one paid request per authorized attempt, and no more attempts.
     */
    static final String OUTCOME_UNKNOWN = "the call's outcome is unknown";

    private AgentClaims() {
    }

    /** A failure kept on the claim: the attempt it ended, whether the orchestrator may retry it, and why. */
    record StoredFailure(int attempt, boolean retryable, String reason) {
    }

    /** The failure that settles {@code attempt} when its owner died mid-call. */
    static StoredFailure unknownOutcome(int attempt) {
        return new StoredFailure(attempt, false, OUTCOME_UNKNOWN);
    }

    static String encode(StoredFailure failure) {
        return FAILED_PREFIX + failure.attempt() + "|" + failure.retryable() + "|" + failure.reason();
    }

    /** The failure a claim keeps; empty for a stored answer, nothing, or a marker that cannot be read. */
    static Optional<StoredFailure> failureOf(String ref) {
        if (ref == null || !ref.startsWith(FAILED_PREFIX)) {
            return Optional.empty();
        }
        String[] parts = ref.split("\\|", 4);
        if (parts.length != 4 || !parts[1].matches("\\d+")) {
            return Optional.empty();
        }
        return Optional.of(new StoredFailure(Integer.parseInt(parts[1]), Boolean.parseBoolean(parts[2]), parts[3]));
    }
}
