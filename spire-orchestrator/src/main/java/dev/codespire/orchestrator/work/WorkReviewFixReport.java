package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import java.util.List;

/**
 * What the fixer's own step summary says about its batch.
 *
 * @param reason why the build must not be published, or null when nothing in the summary holds it
 * @param left   the targets it left, to be kept on the batch
 */
record WorkReviewFixReport(String reason, List<WorkReviewFixPrompt.Left> left) {

    /**
     * What a build's result carries of the fixer's report.
     *
     * @param summary    null when the fixer wrote none, or none that could be read
     * @param ready      the build reached a checkpoint, so silence would let it be pushed
     * @param successful the build did not fail
     */
    record Told(StepSummary summary, boolean ready, boolean successful) {
        static Told by(RunResult result, WorkItemTransitions.PhaseResult usage) {
            StepSummary summary = switch (result) {
                case RunResult.RunWorkReady ready -> ready.stepSummary();
                case RunResult.RunFailed failed -> failed.stepSummary();
                case RunResult.RunFinished finished -> finished.stepSummary();
                default -> null;
            };
            return new Told(summary, result instanceof RunResult.RunWorkReady, usage.successful());
        }
    }

    static WorkReviewFixReport of(WorkReviewFixRows.Stored stored, Told told) {
        // A summary that is missing or could not be read may have named a check the fixer did not repair.
        if (told.summary() == null)
            return new WorkReviewFixReport(told.ready() && told.successful() && stored.strict() ? unreported(stored) : null, List.of());
        WorkReviewFixReport report = read(stored, told.summary());
        // A build that failed can still name what its fixer left; that it reported nothing is no news then.
        return told.ready() || !report.left().isEmpty() ? report : new WorkReviewFixReport(null, List.of());
    }

    private static WorkReviewFixReport read(WorkReviewFixRows.Stored stored, StepSummary summary) {
        List<WorkReviewFixPrompt.Target> targets = stored.targets();
        if (!stored.strict()) {
            List<WorkReviewFixPrompt.Left> left = WorkReviewFixPrompt.leftOf(summary, targets.size());
            return new WorkReviewFixReport(WorkReviewFixPrompt.leavesABlocker(left, targets, summary) ? "review_fix_findings_left" : null, left);
        }
        List<WorkReviewFixPrompt.Left> left = WorkReviewFixPrompt.checksLeft(summary, targets.size());
        if (!left.isEmpty()) return new WorkReviewFixReport(WorkReviewFixRows.conflicts(stored.base()) ? "review_fix_conflict_left" : "review_fix_checks_left", left);
        // A deviation that was not read or not understood may name a target too, so half a report publishes nothing.
        boolean unclear = summary.deviationsIncomplete() || WorkReviewFixPrompt.leftUnclear(summary, targets.size());
        return new WorkReviewFixReport(unclear ? unreported(stored) : null, List.of());
    }

    /** With a conflict target, nothing pushed means the conflict still holds the pull request. */
    private static String unreported(WorkReviewFixRows.Stored stored) {
        return WorkReviewFixRows.conflicts(stored.base()) ? "review_fix_conflict_left" : "review_fix_checks_unreported";
    }
}
