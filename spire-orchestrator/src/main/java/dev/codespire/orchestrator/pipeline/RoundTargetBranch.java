package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.readmodel.ReviewRoundState;
import org.jboss.logging.Logger;

/**
 * A pull request's target branch as its round count sees it (round-aware re-review slice 4): a change starts the count
 * again. Compared with the branch recorded at the first admitted run or the last reset, never with {@code dest_branch},
 * which every webhook refreshes. Unknown on either side is no change. The round count is an aid: a read or a write
 * that fails is logged and never stops a review.
 */
final class RoundTargetBranch {

    private static final Logger LOG = Logger.getLogger(RoundTargetBranch.class);

    private final ReviewRoundState state;
    private final String reviewId;
    private final String branch;

    RoundTargetBranch(ReviewRoundState state, String reviewId, String branch) {
        this.state = state;
        this.reviewId = reviewId;
        this.branch = branch == null || branch.isBlank() ? null : branch;
    }

    /** Whether the target branch changed since the round count started; a failed read is no change, logged. */
    boolean changed() {
        if (branch == null) {
            return false;
        }
        try {
            return state.targetBranchOf(reviewId).filter(b -> !b.isBlank()).map(b -> !b.equals(branch)).orElse(false);
        } catch (RuntimeException unreadable) {
            LOG.errorf(unreadable, "Could not read the round target branch of %s -- a retarget is not seen", reviewId);
            return false;
        }
    }

    /** Starts the round count again on the new branch: the next round is a full review. */
    void startCountAgain() {
        if (branch == null) {
            return;
        }
        try {
            state.resetRounds(reviewId, branch);
            LOG.infof("The target branch of %s changed to %s -- the round count starts again", reviewId, branch);
        } catch (RuntimeException unwritable) {
            LOG.errorf(unwritable, "Could not start the round count of %s again", reviewId);
        }
    }

    /** Records the branch the round count belongs to, the first time; a recorded one is never replaced. */
    void recordFirst() {
        if (branch == null) {
            return;
        }
        try {
            state.recordTargetBranch(reviewId, branch);
        } catch (RuntimeException unwritable) {
            LOG.errorf(unwritable, "Could not record the round target branch of %s", reviewId);
        }
    }
}
