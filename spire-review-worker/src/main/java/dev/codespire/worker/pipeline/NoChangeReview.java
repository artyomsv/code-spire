package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;

/**
 * A Re-run on the head the last complete review read, with no finding open, makes no model call (round-aware
 * re-review, slice 3, spec §6): after a reply withdrew the last open finding, the Re-run posts the verdict the
 * declines now allow without paying for a review of code nobody changed. The empty result goes through the usual post
 * step, which carries the verdict. API path only. A full round (Re-run as full review, slice 4) always calls the model:
 * the operator asked for a fresh read.
 */
final class NoChangeReview {

    private static final Logger LOG = Logger.getLogger(NoChangeReview.class);

    private NoChangeReview() {
    }

    /** The empty result to post instead of a review call, or empty when the command needs one. */
    static Optional<ReviewResult> of(GenerateReview command) {
        PriorRun prior = command.priorRun();
        if (command.reviewRound() != null && command.reviewRound().mode() == ReviewRound.Mode.FULL) {
            return Optional.empty();
        }
        if (prior == null || !prior.complete() || !prior.findings().isEmpty() || prior.headCommit() == null
                || !Commits.matches(prior.headCommit(), command.commit())) {
            return Optional.empty();
        }
        return Optional.of(new ReviewResult(List.of(), ReviewResult.NO_CALL_SUMMARY, null));
    }

    /** Emits the empty result when {@link #of} gives one; true when it did, so the caller makes no call. */
    static boolean emitted(GenerateReview command, ResultsEmitter results) {
        Optional<ReviewResult> result = of(command);
        result.ifPresent(r -> {
            LOG.infof("No change since the last review of %s and nothing open: no model call", command.reviewId());
            results.emit(new ReviewGenerated(command.reviewId(), command.prId(), command.commit(), r)
                    .withRun(command.agents().run()));
        });
        return result.isPresent();
    }
}
