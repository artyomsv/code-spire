package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkAutomaticRetry.Change;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
import java.util.Optional;

/**
 * What one look at a waiting item found outside of it, and whether that is a change (artyomsv/code-spire#754). Pure, so the
 * same question is asked before the locks and under them.
 *
 * @param pullRequest the pull request as the forge reported it
 * @param review the row of its review
 * @param posted what the posted review holds open, or null when it is no whole result, or nobody asked
 */
record WorkAutomaticRetryLook(LandState pullRequest, WorkReviewStatusReader.Observation review, WorkReview.Posted posted) {
    private static final String CONFLICTS = "dirty";
    private static final String STILL_COMPUTED = "unknown";
    private static final String DRAFT = "draft";
    private static final String FULL_COMMIT = "[0-9a-f]{40}";

    /**
     * The change that lets the item go on, or empty. A conflict is asked first: a pull request that conflicts never goes
     * to a gate.
     */
    Optional<Change> change(WorkItemEvent item, WorkAutomaticRetryFacts.Facts facts) {
        if (facts.busy() || !holds(item.progress().execution().head())) return Optional.empty();
        if (WorkAutomaticRetry.landGate(item)) {
            ChecksVerdict verdict = ChecksVerdict.of(pullRequest, item.progress().execution().head());
            return facts.kinds().contains(Kind.REPAIR) && reviewClear() && (verdict.conflicting() || mergeStateKnown())
                    && verdict.merge() != null && verdict.merge().repairable() && verdict.red().stream().anyMatch(FailedCheck::describedStatus)
                    ? Optional.of(Change.LAND_STATUS) : Optional.empty();
        }
        boolean atLand = WorkItemLifecycle.landHandedOver(item);
        if (CONFLICTS.equals(pullRequest.mergeableState()))
            return facts.kinds().contains(Kind.REPAIR) && baseIsNew(facts)
                    ? Optional.of(atLand ? Change.LAND_CONFLICT : Change.NEW_CONFLICT) : Optional.empty();
        if (!facts.kinds().contains(Kind.CONTINUE) || !reviewClear()) return Optional.empty();
        if (atLand) return landClear() ? Optional.of(Change.LAND_CLEAR) : Optional.empty();
        return mergeStateKnown() ? Optional.of(Change.REVIEW_PASSED) : Optional.empty();
    }

    /** Another head is a person's push, and a draft is a person's wish to wait: neither is Spire's to go on with. */
    boolean holds(String head) {
        return "open".equals(pullRequest.state()) && !pullRequest.merged() && head.equals(pullRequest.headSha())
                && !Boolean.TRUE.equals(pullRequest.draft()) && !DRAFT.equals(pullRequest.mergeableState());
    }

    private boolean baseIsNew(WorkAutomaticRetryFacts.Facts facts) {
        String tip = pullRequest.baseSha();
        return tip != null && tip.matches(FULL_COMMIT) && !facts.mergedBases().contains(tip);
    }

    private boolean reviewClear() {
        return review.reason() == null && posted != null && posted.clear();
    }

    private boolean landClear() {
        return WorkLandDecision.MERGEABLE.contains(String.valueOf(pullRequest.mergeableState()))
                && pullRequest.checks() != null && pullRequest.checks().state() == Checks.PASSED;
    }

    private boolean mergeStateKnown() {
        return pullRequest.mergeable() != null && pullRequest.mergeableState() != null
                && !STILL_COMPUTED.equals(pullRequest.mergeableState());
    }
}
