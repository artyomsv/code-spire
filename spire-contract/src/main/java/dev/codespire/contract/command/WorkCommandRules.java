package dev.codespire.contract.command;

import dev.codespire.contract.command.RunCommand.ExecuteRun;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.VerifyCommands;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.work.WorkRunBinding;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** What the commands to a run worker refuse when they are made. Each command calls the rules it has. */
final class WorkCommandRules {

    private WorkCommandRules() {
    }

    static void requireWholeStart(String runId, String head) {
        boolean isHalf = (runId == null) != (head == null);
        if (isHalf || runId != null && (runId.isBlank() || !head.matches("[0-9a-f]{40}"))) {
            throw new IllegalArgumentException("A checkpoint start names its held run and its full head");
        }
    }

    static void requireInstruction(String instruction) {
        if (instruction == null || instruction.isBlank()) {
            throw new IllegalArgumentException("a steer must carry an instruction; an empty one"
                    + " would reach the agent as a turn that says nothing and cost a model call");
        }
        if (instruction.length() > RunCommand.SteerRun.MAX_INSTRUCTION_CHARS) {
            throw new IllegalArgumentException("a steer instruction of " + instruction.length() + " characters is over the "
                    + RunCommand.SteerRun.MAX_INSTRUCTION_CHARS + " limit; it rides every copy of the command, the"
                    + " dead-letter row and the transcript");
        }
    }

    static void requireBuild(String runId, ExecuteRun execution, WorkRunBinding work) {
        Objects.requireNonNull(execution, "Build execution is required");
        Objects.requireNonNull(work, "A work binding is required");
        if (!execution.runId().equals(runId)) {
            throw new IllegalArgumentException("The work command must name its execution run");
        }
        // A land fix (M4 slice 7a) pushes to the item's own pull request branch; never to any other existing branch.
        if (execution.existingBranch() && !execution.branch().startsWith(RunCommand.ExecuteWorkRun.ITEM_BRANCH_PREFIX)) {
            throw new IllegalArgumentException("Prepared item builds may push only to their own existing "
                    + RunCommand.ExecuteWorkRun.ITEM_BRANCH_PREFIX + " branch");
        }
    }

    static void requireMergedBase(ExecuteRun execution, String mergedBaseTip) {
        if (mergedBaseTip == null) {
            return;
        }
        if (!execution.existingBranch()) {
            throw new IllegalArgumentException("Only a build on the item's own branch merges its pull request base");
        }
        if (!mergedBaseTip.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("A merged base tip must be a full commit sha");
        }
    }

    static void requireStart(ExecuteRun execution, boolean checkpointRequired, SealedBuildStore startStore) {
        if (execution.startFromRunId() != null) {
            return;
        }
        if (checkpointRequired) {
            throw new IllegalArgumentException("Only a build that starts from a checkpoint can require it");
        }
        if (startStore != null) {
            throw new IllegalArgumentException("Only a build that starts from a checkpoint reads one from a build store");
        }
    }

    /**
     * Refused here rather than left to the read-only publisher, which could not push either: a draft reads the base, so
     * a checkpoint start or a push target is a command that should never have been built.
     */
    static void requireDraft(String runId, ExecuteRun execution, WorkDraftBinding draft) {
        Objects.requireNonNull(execution, "A draft execution is required");
        Objects.requireNonNull(draft, "A draft binding is required");
        if (!execution.runId().equals(runId)) {
            throw new IllegalArgumentException("The draft command must name its execution run");
        }
        if (execution.startFromRunId() != null) {
            throw new IllegalArgumentException("A draft run starts from the base, never a checkpoint");
        }
        if (execution.existingBranch()) {
            throw new IllegalArgumentException("A draft run pushes nothing, so it names no existing branch");
        }
        String branch = RunCommand.ExecuteWorkDraftRun.DRAFT_BRANCH_PREFIX + draft.attemptId();
        if (!execution.branch().equals(branch)) {
            throw new IllegalArgumentException("A draft run clones onto " + branch + ", not " + execution.branch());
        }
    }

    /**
     * Refused here for the reason a draft run refuses them: a review reads the head it was asked about and pushes
     * nothing, so a checkpoint start or a push target is a command that should never have been built.
     */
    static void requireReview(String runId, ExecuteRun execution, ReviewRunBinding review) {
        Objects.requireNonNull(execution, "A review execution is required");
        Objects.requireNonNull(review, "A review binding is required");
        if (!execution.runId().equals(runId)) {
            throw new IllegalArgumentException("The review command must name its execution run");
        }
        if (execution.startFromRunId() != null) {
            throw new IllegalArgumentException("A review run reads its head, never a checkpoint");
        }
        if (execution.existingBranch()) {
            throw new IllegalArgumentException("A review run pushes nothing, so it names no existing branch");
        }
    }

    static void requirePublication(String runId, WorkPublicationPermit permit, String scmCredential) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("A publication run is required");
        }
        Objects.requireNonNull(permit, "A publication permit is required");
        if (scmCredential == null || scmCredential.isBlank()) {
            throw new IllegalArgumentException("A publication credential is required");
        }
    }

    static void requireVerify(String runId, WorkRunBinding work, UUID attemptId, String head) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("A verify names its held run");
        }
        Objects.requireNonNull(work, "A verify binds the exact build");
        Objects.requireNonNull(attemptId, "A verify names its attempt");
        if (head == null || !head.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("A verify names its full head");
        }
    }

    /** The commands of a verify, copied and checked. */
    static List<String> commands(List<String> commands) {
        List<String> copied = List.copyOf(Objects.requireNonNull(commands, "commands"));
        VerifyCommands.requireValid(copied);
        return copied;
    }

    /** One image for each command, copied; empty when they all are the agent image, or when an older sender named none. */
    static List<CheckImage> checkImages(List<CheckImage> images, int commands) {
        if (images == null || images.stream().allMatch(CheckImage::isAgent)) {
            return List.of();
        }
        if (images.size() != commands) {
            throw new IllegalArgumentException("A verify names one image for each command");
        }
        return List.copyOf(images);
    }

    static void requireTime(long timeoutSeconds) {
        if (timeoutSeconds < 1) {
            throw new IllegalArgumentException("A verify needs a time limit");
        }
    }
}
