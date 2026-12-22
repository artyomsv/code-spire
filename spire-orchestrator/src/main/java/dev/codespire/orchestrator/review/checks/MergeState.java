package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.LandState;

/**
 * Whether a pull request conflicts with its base branch, as the forge says it.
 *
 * @param baseBranch the branch the pull request merges into
 * @param baseTip    that branch's commit when the forge was asked: what a repair merges
 */
public record MergeState(boolean conflicts, String baseBranch, String baseTip) {

    private static final String DIRTY = "dirty";

    /** Null while the forge has not worked it out: that is neither answer. */
    static MergeState of(LandState pullRequest) {
        boolean conflicts = DIRTY.equals(pullRequest.mergeableState());
        if (!conflicts && !Boolean.TRUE.equals(pullRequest.mergeable())) return null;
        return new MergeState(conflicts, pullRequest.baseBranch(), pullRequest.baseSha());
    }
}
