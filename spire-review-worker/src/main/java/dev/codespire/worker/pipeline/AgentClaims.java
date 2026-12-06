package dev.codespire.worker.pipeline;

import java.time.Duration;
import java.util.Optional;

/**
 * One agent's claim across the orchestrator's attempts (review agents 2b, review of PR #502). An attempt that fails keeps
 * its outcome on the claim, {@code FAILED|<attempt>|<retryable>|<reason>}, instead of freeing it, so a second copy of the
 * same command replays that failure and pays for nothing, even after a failure marked not retryable. Only the next
 * attempt, which the orchestrator dispatches by its own retry rule and spend gate, takes the claim over; a stored answer
 * is never taken over. The reasons are the worker's fixed categories, so the marker holds no source and no secret.
 */
final class AgentClaims {

    static final String FAILED_PREFIX = "FAILED|";

    private AgentClaims() {
    }

    /** A failure kept on the claim: the attempt it ended, whether the orchestrator may retry it, and why. */
    record StoredFailure(int attempt, boolean retryable, String reason) {
    }

    /** One delivery's claim: the slot, how long a call holds it, and the attempt the command is. */
    record Request(CommentIdempotencyStore.Slot slot, Duration lease, int attempt) {
    }

    /**
     * Claims the slot for the request's attempt. A failure kept by an earlier attempt is taken over, by one delivery
     * only (the others find its lease live); anything else is the store's leased claim as it stands.
     */
    static CommentIdempotencyStore.Leased claim(CommentIdempotencyStore store, Request request) {
        CommentIdempotencyStore.Leased leased = store.claimLeased(request.slot(), request.lease());
        if (leased instanceof CommentIdempotencyStore.Leased.Posted posted
                && failureOf(posted.postedRef()).filter(kept -> kept.attempt() < request.attempt()).isPresent()) {
            return store.reclaim(request.slot(), posted.postedRef()) ? new CommentIdempotencyStore.Leased.Won()
                    : new CommentIdempotencyStore.Leased.Held();
        }
        return leased;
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
