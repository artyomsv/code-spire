package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;

import java.util.List;
import java.util.Map;

/** A review whose current commit was started afresh in {@link #CLAIM_ROUND} (artyomsv/code-spire#783). */
final class ClaimRoundFakes {

    static final int CLAIM_ROUND = 5;

    private ClaimRoundFakes() {
    }

    /** {@code real} with that one fact added to its state. */
    static ReviewLifecycleService startedAfresh(ReviewLifecycleService real) {
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                return real.handle(reviewId, command);
            }

            @Override
            public ReviewState currentState(String reviewId) {
                ReviewState state = real.currentState(reviewId);
                return new ReviewState(state.reviewId(), state.repo(), state.prId(), state.status(), state.currentCommit(),
                        state.reviewedCommits(), state.summaryCommentId(), state.threads(), state.raisedFindingComments(),
                        state.round(), state.cancelReason(), state.runTrigger(),
                        state.failurePhase(), Map.of(state.currentCommit(), CLAIM_ROUND));
            }
        };
    }
}
