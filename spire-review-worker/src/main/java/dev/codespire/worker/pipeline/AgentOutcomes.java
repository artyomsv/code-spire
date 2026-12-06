package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import org.jboss.logging.Logger;

/**
 * Keeps one attempt's outcome, its answer or its failure, on that attempt's own claim (review of PR #502, H-4). A slow
 * worker whose claim a later copy settled after the lease ("the call's outcome is unknown"), or whose claim the next
 * attempt took over, neither overwrites what is there nor announces a second outcome: its answer and its usage are
 * dropped, and the review keeps the outcome already announced (docs/UNVERIFIED.md, review agents). A store that fails
 * is tried again (issue #503, mole): a paid answer never becomes a failed call, and a write that committed before its
 * connection failed is recognised as kept, never overwritten.
 */
final class AgentOutcomes {

    private static final Logger LOG = Logger.getLogger(AgentOutcomes.class);

    /** How often one outcome's store is tried before the claim is left to its lease ({@link NotKept}). */
    static final int STORE_TRIES = 1;

    private final CommentIdempotencyStore store;

    AgentOutcomes(CommentIdempotencyStore store) {
        this.store = store;
    }

    /**
     * True when {@code ref} is kept on the command's own claim; false, logged, when the claim is no longer its own.
     * {@link NotKept} when every try failed: the claim stays this attempt's, unposted.
     */
    boolean keep(GenerateAgentReview command, String key, String ref) {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(command.reviewId(), command.commit(), key);
        RuntimeException last = null;
        for (int tried = 1; tried <= STORE_TRIES; tried++) {
            try {
                if (stored(slot, command.attempt(), ref)) {
                    return true;
                }
                LOG.warnf("GenerateAgentReview %s attempt %d for %s finished after its claim was settled or taken"
                        + " over; its outcome is dropped, not announced", key, command.attempt(), command.reviewId());
                return false;
            } catch (RuntimeException e) {
                last = e;
                LOG.warnf(e, "Storing GenerateAgentReview %s attempt %d for %s failed (try %d of %d)", key,
                        command.attempt(), command.reviewId(), tried, STORE_TRIES);
            }
        }
        throw new NotKept(last);
    }

    /** Written now, or by an earlier try that committed before its connection failed (its own ref is there). */
    private boolean stored(CommentIdempotencyStore.Slot slot, int attempt, String ref) {
        return store.storeOwned(slot, attempt, ref) || ref.equals(store.outcome(slot, attempt));
    }

    /**
     * An outcome the store could not keep. Never a failed call: the claim keeps this attempt, unposted, and the record
     * is nacked; a later copy replays a store that did commit, or settles the claim after its lease as unknown.
     */
    static final class NotKept extends RuntimeException {

        NotKept(RuntimeException cause) {
            super("the agent's outcome could not be stored", cause);
        }
    }
}
