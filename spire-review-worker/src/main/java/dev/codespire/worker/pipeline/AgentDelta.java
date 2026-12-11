package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;

/**
 * What one API agent call reads in its round (round-aware re-review, slice 2): the change since the last reviewed head,
 * limited to the pull request's own diff, kept only while the target branch did not move back ({@link ReviewBase}).
 * Kept apart from {@link AgentReviewWorker}, which already held more than a reader can (review of PR #535).
 */
final class AgentDelta {

    private final CommentIdempotencyStore idempotency;
    private final DiffSource source;

    AgentDelta(CommentIdempotencyStore idempotency, DiffSource source) {
        this.idempotency = idempotency;
        this.source = source;
    }

    /** The round's delta for {@code command} against the pull request {@code pr} and its diff at this head. */
    ReviewDelta of(GenerateAgentReview command, PullRequest pr, Diff diff) {
        InterHeadDiff interHead = new ReviewBase(idempotency, source, ReviewBase.Target.of(command.reviewId(), pr))
                .limit(interHead(command, diff));
        return ReviewDelta.of(interHead, command.reviewRound(), command.priorRun(), diff.files());
    }

    /**
     * The change since the last reviewed head, limited to the pull request's files. Read only from round 2; each agent
     * reads its own, so a fault on one gives that agent the whole change.
     */
    private InterHeadDiff interHead(GenerateAgentReview command, Diff diff) {
        if (command.reviewRound() == null || command.reviewRound().mode() == ReviewRound.Mode.FULL
                || command.priorRun() == null) {
            return new InterHeadDiff.NotBounded();
        }
        InterHeadDiff fetched = InterHeadDiff.fetch(source,
                new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit()),
                command.priorRun().headCommit());
        return InterHeadDiff.withinPullRequest(fetched, diff, command.commit());
    }
}
