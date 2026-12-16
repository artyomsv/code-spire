package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.llm.ReviewPromptBuilder;

import java.util.List;

/**
 * What one API agent call reads in its round (round-aware re-review, slice 2): the change since the last reviewed head,
 * limited to the pull request's own diff, kept only while the target branch did not move back ({@link ReviewBase}).
 * Kept apart from {@link AgentReviewWorker}, which already held more than a reader can (review of PR #535).
 */
final class AgentDelta {

    /**
     * What the call reads: the review input with the round's diff, the round text for its system message, and the
     * last reviewed head when that diff is the change since it (null for the whole change or the agent's whole slice).
     */
    record Input(ReviewPromptBuilder.ReviewInput input, String roundText, String deltaFrom) {

        /** The answer, saying what it read ({@link ReviewResult#deltaFrom}). */
        ReviewResult named(ReviewResult answer) {
            return deltaFrom == null ? answer : answer.withDeltaFrom(deltaFrom);
        }
    }

    private final CommentIdempotencyStore idempotency;
    private final DiffSource source;
    private final List<ContextItem> context;

    AgentDelta(CommentIdempotencyStore idempotency, DiffSource source, List<ContextItem> context) {
        this.idempotency = idempotency;
        this.source = source;
        this.context = context;
    }

    /** The call's input for {@code command} against the pull request {@code pr} and its diff at this head. */
    Input of(GenerateAgentReview command, PullRequest pr, Diff diff) {
        InterHeadDiff interHead = new ReviewBase(idempotency, source, ReviewBase.Target.of(command.reviewId(), pr))
                .deltaOf(interHead(command, diff), diff, command.commit());
        ReviewDelta delta = AgentCallPrompt.forAgent(command, ReviewDelta.of(interHead, command.reviewRound(),
                command.priorRun(), diff.files()), diff.files(), context);
        return new Input(new ReviewPromptBuilder.ReviewInput(pr, delta.patches(), context,
                AgentCallPrompt.exclusions(command)), delta.roundText(), delta.from());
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
