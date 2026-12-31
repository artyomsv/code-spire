package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.LandState;

/**
 * Whether a pull request conflicts with its base branch, as the forge says it.
 *
 * @param baseBranch the branch the pull request merges into
 * @param baseTip    that branch's commit when the forge was asked: what a repair merges; blank when it was not known
 */
public record MergeState(boolean conflicts, String baseBranch, String baseTip) {

    private static final String DIRTY = "dirty";

    /** Whether the commit to merge is known in full. A repair of an unknown one fails and spends the head's only try. */
    public boolean repairable() {
        return baseBranch != null && !baseBranch.isBlank() && baseTip != null && baseTip.matches("[0-9a-f]{40}");
    }

    /** Null while the forge has not worked it out: that is neither answer. */
    static MergeState of(LandState pullRequest) {
        boolean conflicts = DIRTY.equals(pullRequest.mergeableState());
        if (!conflicts && !Boolean.TRUE.equals(pullRequest.mergeable())) return null;
        return new MergeState(conflicts, pullRequest.baseBranch(), pullRequest.baseSha());
    }
}
