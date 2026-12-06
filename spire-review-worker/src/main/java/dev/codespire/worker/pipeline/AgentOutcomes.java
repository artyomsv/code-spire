package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import org.jboss.logging.Logger;

/**
 * Keeps one attempt's outcome, its answer or its failure, on that attempt's own claim (review of PR #502, H-4). A slow
 * worker whose claim a later copy settled after the lease ("the call's outcome is unknown"), or whose claim the next
 * attempt took over, neither overwrites what is there nor announces a second outcome: its answer and its usage are
 * dropped, and the review keeps the outcome already announced (docs/UNVERIFIED.md, review agents).
 */
final class AgentOutcomes {

    private static final Logger LOG = Logger.getLogger(AgentOutcomes.class);

    private final CommentIdempotencyStore store;

    AgentOutcomes(CommentIdempotencyStore store) {
        this.store = store;
    }

    /** True when {@code ref} is kept on the command's own claim; false, logged, when the claim is no longer its own. */
    boolean keep(GenerateAgentReview command, String key, String ref) {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(command.reviewId(), command.commit(), key);
        if (store.storeOwned(slot, command.attempt(), ref)) {
            return true;
        }
        LOG.warnf("GenerateAgentReview %s attempt %d for %s finished after its claim was settled or taken over;"
                + " its outcome is dropped, not announced", key, command.attempt(), command.reviewId());
        return false;
    }
}
