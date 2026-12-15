package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.readmodel.ReviewRoundState;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A {@link ReviewRoundState} for saga tests (round-aware re-review slice 4): the round's target branch in a field, each
 * reset recorded as {@code reviewId:targetBranch}. Every method a saga reaches is overridden, because the real one
 * opens a database (CLAUDE.md, saga fakes).
 */
class RecordingRoundState extends ReviewRoundState {

    /** The target branch the round count belongs to; null until a run is admitted. */
    String targetBranch;
    final List<String> resets = new ArrayList<>();

    @Override
    public Optional<String> targetBranchOf(String reviewId) {
        return Optional.ofNullable(targetBranch);
    }

    @Override
    public void recordTargetBranch(String reviewId, String branch) {
        if (targetBranch == null) {
            targetBranch = branch;
        }
    }

    @Override
    public void resetRounds(String reviewId, String branch) {
        resets.add(reviewId + ":" + branch);
        targetBranch = branch == null ? targetBranch : branch;
    }
}
