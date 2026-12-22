package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
import dev.codespire.orchestrator.review.checks.ChecksWait;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.review.checks.StartReviewSetting;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/**
 * Review {@code auto} on a head whose review was skipped because its checks failed: reads why they failed, then starts
 * one repair batch or hands the item over. Every forge read is made before the locks, so each fact it rests on is read
 * again under them.
 */
@ApplicationScoped
public class WorkReviewCheckRepairs {
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkSourceRegistry sources;
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReviewFixes reviewFixes;
    @Inject WorkReviewFixModel models;
    @Inject WorkReviewChecks checks;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    /** The review gate's own read: the live pull request and the checks the repository waits for (V151). */
    @Inject ChecksReader gate;

    /** An item at review and the skipped review it was seen with. */
    record Skip(WorkItemEvent item, WorkReviewStatusReader.Observation observed) {}

    /**
     * What was read before the locks: who and what policy the item acts under, why its checks failed, and the "Wait for"
     * setting they were read in (null when the gate could not read them at all).
     */
    private record Measured(WorkItemTransitions.Observation authority, WorkReviewChecks.Evidence evidence, boolean sameModel,
                            CheckScope asked) {}

    /** Reads this service's own rows only, so the review sweep may ask it for every item. */
    boolean repairable(Skip skip) {
        WorkReviewStatusReader.Observation observed = skip.observed();
        return "review_skipped".equals(observed.reason()) && WorkReview.reviewAuto(skip.item()) && observed.open()
                && observed.runToken() != null && observed.round() > 0 && checksFailed(skip.item(), observed);
    }

    /** Nothing is written while a forge cannot be read or the checks may still pass: the next try reads again. */
    void repair(Skip skip) {
        Measured measured = measure(skip);
        if (measured == null) return;
        Decision decision = new Decision(skip, measured);
        // The round lock owns a separate connection and outlives the item transaction's commit.
        rounds.holding(skip.observed().review(), () -> transitions.underLock(skip.item().workItemId(),
                (c, history, item) -> still(c, item, decision) ? decide(c, history, decision) : null));
    }

    private record Decision(Skip skip, Measured measured) {}

    private Measured measure(Skip skip) {
        WorkItemEvent item = skip.item();
        WorkSourceRegistry.Source source = sources.get(item.sourceId()).orElseThrow();
        String review = skip.observed().review();
        if (!item.repositoryId().equals(source.repositoryId())
                || !review.equals(ReviewIds.reviewId(source.repository(), item.progress().execution().pullRequest().number()))) return null;
        WorkItemTransitions.Observation authority = transitions.observe(item.sourceId(), item.issue());
        if (!selected(authority, item)) return null; // The next intake pass gives the item its new policy.
        ChecksVerdict verdict = gate.read(ChecksWait.admitted(
                new ChecksWait.Run(review, item.progress().execution().head(), skip.observed().round()), item.repositoryId()));
        WorkReviewChecks.Evidence evidence = evidence(item, verdict);
        return evidence == null ? null : new Measured(authority, evidence, models.sameModel(item), verdict.asked());
    }

    /**
     * Null while the checks may still change: one of them runs, all of them pass (the check resolver starts that review)
     * or this read failed and the next may answer. A gate the reviewer may no longer read, or whose check list is longer
     * than one read, never answers, so the operator hears of it.
     */
    private WorkReviewChecks.Evidence evidence(WorkItemEvent item, ChecksVerdict verdict) {
        if (!verdict.pullRequestOpen()) return null;
        if (verdict.lasting()) return new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.INSUFFICIENT);
        return verdict.kind() == ChecksVerdict.Kind.RED ? checks.read(item, verdict.red()) : null;
    }

    /** The dispatcher refuses a build whose policy moved on ({@code policy_changed_before_dispatch}); so does this. */
    private boolean selected(WorkItemTransitions.Observation authority, WorkItemEvent item) {
        return authority.evidence().failure() == null && authority.policy().revision() == item.policyRevision()
                && transitions.select(authority, item).equals(item.policy());
    }

    private boolean still(Connection c, WorkItemEvent item, Decision decision) throws SQLException {
        WorkReviewStatusReader.Observation observed = decision.skip().observed();
        if (!WorkReview.sameAttempt(decision.skip().item(), item) || !WorkReview.reviewAuto(item)
                || !transitions.current(c, decision.measured().authority())) return false;
        // Taken before the person's /fix is looked for and held until the batch's row commits.
        WorkReviewFixRows.lock(c, observed.review());
        return observed.equals(statuses.locked(c, item)) && stillSkipped(c, item, decision) && checksFailed(item, observed);
    }

    private WorkItemTransitions.Outcome decide(Connection c, List<EventEnvelope> history, Decision decision)
            throws SQLException, IOException {
        String review = decision.skip().observed().review();
        WorkReviewFixRows.withdrawStale(c, review);
        if (!WorkReviewFixRows.manualFixLive(c, review))
            return reviewFixes.checks(c, history, new WorkReviewFixes.CheckRepair(review, decision.measured().evidence(),
                    decision.measured().sameModel()));
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (!WorkReviewFixes.MANUAL_FIX_RUNNING.equals(item.reason()))
            store.appendDecision(c, history, WorkItemLifecycle.state(item, "active", WorkReviewFixes.MANUAL_FIX_RUNNING,
                    "REVIEW_WAITING", item.gate(), item.progress()), "review-wait:" + UUID.randomUUID());
        return null;
    }

    private boolean checksFailed(WorkItemEvent item, WorkReviewStatusReader.Observation observed) {
        ReviewState state = lifecycle.currentState(observed.review());
        return state.status() == ReviewState.Status.CANCELLED && ChecksWaitStatus.CHECKS_FAILED.equals(state.cancelReason())
                && observed.round() == state.round() && item.progress().execution().head().equals(state.currentCommit());
    }

    // Revival claims the row before taking the round lock. Freeze the claim through the item commit. A verdict read in
    // one "Wait for" setting decides nothing after a save of another, as in the review wait's own claim.
    private static boolean stillSkipped(Connection c, WorkItemEvent item, Decision decision) throws SQLException {
        WorkReviewStatusReader.Observation observed = decision.skip().observed();
        CheckScope asked = decision.measured().asked();
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM review_checks_wait WHERE review_id=? AND repository_id=?"
                + " AND head_commit=? AND round=? AND state='skipped'" + (asked == null ? "" : StartReviewSetting.STILL_ASKED)
                + " FOR SHARE")) {
            ps.setString(1, observed.review());
            ps.setObject(2, item.repositoryId());
            ps.setString(3, item.progress().execution().head());
            ps.setInt(4, observed.round());
            if (asked != null) StartReviewSetting.bindStillAsked(ps, 5, asked);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
