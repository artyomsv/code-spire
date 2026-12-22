package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.StepSummary;
import java.util.List;

/**
 * What the fixer's own step summary says about its batch.
 *
 * @param reason why the build must not be published, or null when nothing in the summary holds it
 * @param left   the targets it left, to be kept on the batch
 */
record WorkReviewFixReport(String reason, List<WorkReviewFixPrompt.Left> left) {

    static WorkReviewFixReport of(WorkReviewFixRows.Stored stored, StepSummary summary) {
        List<WorkReviewFixPrompt.Target> targets = stored.targets();
        if (!stored.strict()) {
            List<WorkReviewFixPrompt.Left> left = WorkReviewFixPrompt.leftOf(summary, targets.size());
            return new WorkReviewFixReport(WorkReviewFixPrompt.leavesABlocker(left, targets, summary) ? "review_fix_findings_left" : null, left);
        }
        List<WorkReviewFixPrompt.Left> left = WorkReviewFixPrompt.checksLeft(summary, targets.size());
        if (!left.isEmpty()) return new WorkReviewFixReport(stored.base() == null ? "review_fix_checks_left" : "review_fix_conflict_left", left);
        // A deviation that was not read or not understood may name a target too, so half a report publishes nothing.
        boolean unclear = summary.deviationsIncomplete() || WorkReviewFixPrompt.leftUnclear(summary, targets.size());
        return new WorkReviewFixReport(unclear ? unreported(stored) : null, List.of());
    }

    /**
     * No usable report. A batch that merges the base always names the conflict, whatever else it repairs: nothing was
     * pushed, so the pull request still conflicts, and its checks cannot start before that is repaired.
     */
    static String unreported(WorkReviewFixRows.Stored stored) {
        return stored.base() == null ? "review_fix_checks_unreported" : "review_fix_conflict_left";
    }
}
