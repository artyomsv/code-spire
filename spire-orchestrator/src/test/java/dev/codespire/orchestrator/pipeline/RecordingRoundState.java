package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.readmodel.ReviewRoundState;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A {@link ReviewRoundState} for saga tests (round-aware re-review slice 4): the round's target branch in a field, each
 * reset recorded as {@code reviewId:targetBranch}, the round limit's hold in a field and each mark recorded. Every
 * method a saga reaches is overridden, because the real one opens a database (CLAUDE.md, saga fakes).
 */
class RecordingRoundState extends ReviewRoundState {

    /** The target branch the round count belongs to; null until a run is admitted. */
    String targetBranch;
    final List<String> resets = new ArrayList<>();
    /** Whether the round limit has held the pull request since the last reset. */
    boolean limitRaised;
    /** Each round limit mark, as {@code reviewId:head:afterPost} (whether a PostComments was already sent). */
    final List<String> marks = new ArrayList<>();
    final List<String> clears = new ArrayList<>();
    /** The commands sent so far, to tell a mark before the post from one after it; empty when not watched. */
    private final List<?> sent;

    RecordingRoundState() {
        this(List.of());
    }

    RecordingRoundState(List<?> sent) {
        this.sent = sent;
    }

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

    @Override
    public boolean roundLimitRaised(String reviewId) {
        return limitRaised;
    }

    @Override
    public void markRoundLimit(String reviewId, String head) {
        boolean afterPost = sent.stream().anyMatch(dev.codespire.contract.command.ActionCommand.PostComments.class::isInstance);
        marks.add(reviewId + ":" + head + ":" + afterPost);
    }

    @Override
    public void clearRoundLimit(String reviewId) {
        clears.add(reviewId);
    }
}
