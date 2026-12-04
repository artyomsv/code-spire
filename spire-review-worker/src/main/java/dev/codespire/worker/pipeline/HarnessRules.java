package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.llm.HarnessReviewInputFiles;

import java.util.List;
import java.util.Set;

/**
 * The repository rule files on the harness path (review quality increments 4a and 4b). The prepare knows which rule
 * files were sent, cut or unreadable, and which sent ones are blocking; the finish does not load the context. So the
 * prepare persists the notes and the blocking names under their own claims, as {@link HarnessScope} persists the prior
 * head, and the finish puts the notes on the result and caps rule findings with the names. Only names and reasons are
 * stored, never a rule's text. A round an older worker prepared has neither, so its rule findings are capped as
 * non-blocking: the cap fails closed.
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

    static String blockingKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "blocking#" + round;
    }

    /** Persists the notes and the blocking names once per round; an empty list stores nothing. */
    void remember(PrepareHarnessReview command, HarnessReviewInputFiles.Rules rules) {
        store(command, rulesKey(command.round()), rules.notes());
        store(command, blockingKey(command.round()), rules.blocking().stream().sorted().toList());
    }

    /** The parsed result with the round's rule notes, its rule findings capped (4b). */
    ReviewResult applied(FinishHarnessReview command, ReviewResult result) {
        return RuleSeverityCap.apply(noted(command, result), Set.copyOf(read(command, blockingKey(command.round()))));
    }

    /** The result with the round's rule notes; unchanged when there are none, or an older worker prepared it. */
    ReviewResult noted(FinishHarnessReview command, ReviewResult result) {
        List<String> notes = read(command, rulesKey(command.round()));
        return notes.isEmpty() ? result : result.withRuleNotes(notes);
    }

    private void store(PrepareHarnessReview command, String key, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        switch (idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
            case CommentIdempotencyStore.Claim.Post ignored -> idempotency.markPosted(command.reviewId(),
                    command.commit(), key, String.join(SEPARATOR, lines.stream().map(n -> n.replace('\n', ' ')).toList()));
        }
    }

    private List<String> read(FinishHarnessReview command, String key) {
        String stored = idempotency.postedFor(command.reviewId(), command.commit()).get(key);
        return stored == null || stored.isBlank() ? List.of() : List.of(stored.split(SEPARATOR));
    }
}
