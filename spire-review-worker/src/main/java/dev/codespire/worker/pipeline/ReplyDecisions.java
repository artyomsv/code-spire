package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Decline;
import dev.codespire.contract.scm.Author;
import dev.codespire.llm.FollowUpAnswer;

/**
 * A reply that withdraws its thread's finding (round-aware re-review, slice 3, spec §5): the model's
 * {@code DECISION: withdrawn} counts only when the person who wrote the reply may decide ({@link ReplyTrust#mayDecide}).
 * The prose alone never counts, and a BLOCKER is refused by the orchestrator's aggregate, which knows the severity.
 */
final class ReplyDecisions {

    private ReplyDecisions() {
    }

    /** The decline {@code author} would make by a reply, or null when they may not decide. */
    static Decline decider(Author author, ReplyTrust trust) {
        if (author == null || !trust.mayDecide(author.providerUserId())) {
            return null;
        }
        return new Decline(Decline.Source.REPLY, author.providerUserId(), author.username());
    }

    /** {@code decider} when the answer withdrew the finding; null otherwise. */
    static Decline of(FollowUpAnswer.Decision decision, Decline decider) {
        return decision == FollowUpAnswer.Decision.WITHDRAWN ? decider : null;
    }

    /** The decider as the harness prepare keeps it for the post: id, a line break, then the handle. */
    static String stored(Decline decider) {
        return decider.actorId() + "\n" + (decider.actorHandle() == null ? "" : decider.actorHandle());
    }

    /** The decider a prepare kept, or null when it kept none. */
    static Decline read(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        int split = stored.indexOf('\n');
        String handle = split < 0 ? "" : stored.substring(split + 1);
        return new Decline(Decline.Source.REPLY, split < 0 ? stored : stored.substring(0, split),
                handle.isEmpty() ? null : handle);
    }
}
