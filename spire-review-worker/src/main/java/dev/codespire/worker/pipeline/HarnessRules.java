package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.review.ReviewResult;

import java.util.List;

/**
 * The rule file notes on the harness path (review quality increment 4a). The prepare knows which rule files were
 * sent, cut or unreadable; the finish does not load the context. So the prepare persists the notes under their own
 * claim, as {@link HarnessScope} persists the prior head, and the finish puts them on the result the posted summary
 * renders. Only the notes are stored (file names and reasons), never a rule's text.
 */
final class HarnessRules {

    private static final String SEPARATOR = "\n";

    private final CommentIdempotencyStore idempotency;

    HarnessRules(CommentIdempotencyStore idempotency) {
        this.idempotency = idempotency;
    }

    static String rulesKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "rules#" + round;
    }

    /** Persists the notes once per round; a round with nothing to say stores nothing. */
    void remember(PrepareHarnessReview command, List<String> notes) {
        if (notes.isEmpty()) {
            return;
        }
        String key = rulesKey(command.round());
        switch (idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
            case CommentIdempotencyStore.Claim.Post ignored -> idempotency.markPosted(command.reviewId(),
                    command.commit(), key, String.join(SEPARATOR, notes.stream().map(n -> n.replace('\n', ' ')).toList()));
        }
    }

    /** The result with the round's rule notes; unchanged when there are none, or an older worker prepared it. */
    ReviewResult noted(FinishHarnessReview command, ReviewResult result) {
        String stored = idempotency.postedFor(command.reviewId(), command.commit()).get(rulesKey(command.round()));
        if (stored == null || stored.isBlank()) {
            return result;
        }
        return result.withRuleNotes(List.of(stored.split(SEPARATOR)));
    }
}
