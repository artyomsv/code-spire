package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkAutomaticRetry.Change;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewFixFindings;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * An automatic try under the locks (artyomsv/code-spire#754): everything it rests on is read again, and its mark and what it
 * starts are one transaction. So a mark without its build or gate cannot exist, and a second orchestrator finds the mark.
 */
@ApplicationScoped
class WorkAutomaticRetryStart {
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkClock clock;
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkAutomaticRetryFacts retryFacts;
    @Inject WorkReviewFixes reviewFixes;
    @Inject ReviewFixFindings findings;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;

    /**
     * An item with a change, as it was seen before the locks.
     *
     * @param revision the length of its history then
     * @param mergedBases the base commits that were merged into its head already
     */
    record Seen(int revision, WorkItemEvent item, WorkAutomaticRetryLook look, Set<String> mergedBases, Change change) {
        /** The same look at the item under another policy. */
        Seen decidedOn(WorkItemEvent checked) {
            return new Seen(revision, checked, look, mergedBases, change);
        }

        String reviewId() { return look.review().review(); }
    }

    /** Evidence of a counted failure at an open land gate, collected before locking. */
    record Status(WorkReviewChecks.Evidence evidence, CheckScope scope) {}

    /** @param authority the ticket and the policy of now @param sameModel whether the repair shares the review's model */
    record Try(Seen seen, WorkItemTransitions.Observation authority, boolean sameModel, Status status) {}

    /** The try qualifies and cannot start now. Thrown under the locks, it takes back what the try wrote. */
    static final class NotStarted extends RuntimeException {
        NotStarted(String reason) {
            super(reason, null, false, false);
        }
    }

    /** The limit that stops this change on the item's policy, or null. */
    static String limitReached(Seen seen) {
        return WorkAutomaticRetryFacts.limitReached(seen.item(), seen.change().kind());
    }

    /** Names the limit that keeps the item from going on, so its page offers to raise it. Null when the item changed. */
    Outcome handOver(Seen seen) {
        return underLocks(seen, (c, history, item) -> stands(c, WorkItemTransitions.facts(history), seen) ? limited(c, history, seen) : null);
    }

    /**
     * Writes the mark and what it starts.
     *
     * @return null when the item, its review or its policy changed since they were read
     * @throws NotStarted when the policy of now, or the phase it would enter, does not let it start
     */
    Outcome start(Try attempt) {
        Seen seen = attempt.seen();
        return underLocks(seen, (c, history, item) -> {
            if (!transitions.current(c, attempt.authority()) || !stands(c, WorkItemTransitions.facts(history), seen)) return null;
            WorkItemTransitions.Observation now = attempt.authority();
            WorkItemEvent checked = item.decision(now.policy().revision(), WorkItemTransitions.authority(now.source()),
                    transitions.select(now, item), item.phase(), item.workflowStatus(), item.reason(), "POLICY_CHECKED",
                    item.gate(), item.progress());
            if (seen.change() == Change.LAND_STATUS) {
                if (checked.policy().selected() == null || !now.source().enabled() || !WorkLandReads.owned(item, now.source())
                        || !item.policy().equals(checked.policy()) || limitReached(seen) != null
                        || new WorkGateEvidence(history, now, checked.policy()).conflict(WorkGateEvidence.Decision.CONTINUE) != null
                        || WorkLandReads.pendingMerge(c, item) || !sameScope(c, item, attempt.status())) return null;
                return marked(c, history, attempt);
            }
            List<WorkItemEvent> facts = new ArrayList<>(WorkItemTransitions.facts(history));
            facts.add(checked);
            if (checked.policy().selected() == null || !stands(c, facts, seen)) throw new NotStarted("policy_does_not_allow_it");
            Outcome limited = limited(c, history, seen.decidedOn(checked));
            return limited != null ? limited : marked(c, history, new Try(seen.decidedOn(checked), now, attempt.sameModel(), null));
        });
    }

    private static boolean sameScope(Connection c, WorkItemEvent item, Status status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT checks_scope FROM repository WHERE id=? FOR SHARE")) {
            ps.setObject(1, item.repositoryId());
            try (ResultSet rows = ps.executeQuery()) { return rows.next() && status.scope().name().equals(rows.getString(1)); }
        }
    }

    /** The locks in the order every review fix takes them, and what was seen read again under them. */
    private Outcome underLocks(Seen seen, WorkItemTransitions.Locked body) {
        String review = seen.reviewId();
        return rounds.holding(review, () -> transitions.underLock(seen.item().workItemId(), (c, history, item) -> {
            if (history.size() != seen.revision() || !seen.item().equals(item)) return null;
            WorkReviewFixRows.lock(c, review);
            return !WorkReviewFixRows.manualFixHolds(c, review) && sameReview(c, item, seen) ? body.apply(c, history, item) : null;
        }));
    }

    private boolean sameReview(Connection c, WorkItemEvent item, Seen seen) throws SQLException {
        WorkReviewStatusReader.Observation review = seen.look().review();
        // A re-run can already be admitted while its header is still being projected.
        if (!review.equals(statuses.locked(c, item))) return false;
        WorkReview.Posted posted = seen.look().posted();
        if (seen.change() == Change.LAND_STATUS) {
            if (posted == null || statuses.superseded(review) || !statuses.ruleOf(item, review.review()).equals(posted.rule())) return false;
        } else if (lifecycle.currentState(review.review()).round() > review.round()) return false;
        return posted == null || findings.read(c, review.review(), posted.rule()).equals(posted.open());
    }

    /** Whether the same change still lets the last of {@code facts} go on. */
    private boolean stands(Connection c, List<WorkItemEvent> facts, Seen seen) throws SQLException {
        WorkAutomaticRetryFacts.Facts now = retryFacts.of(c, facts, seen.look().review());
        return seen.look().change(facts.getLast(), now).equals(Optional.of(seen.change()));
    }

    /** Hands the item over again for its limit; null when no limit stops it. */
    private Outcome limited(Connection c, List<EventEnvelope> history, Seen seen) throws SQLException, IOException {
        String limit = limitReached(seen);
        if (limit == null) return null;
        WorkItemEvent item = seen.item();
        boolean atLand = WorkItemLifecycle.landHandedOver(item);
        String atReview = seen.change().kind() == Kind.REPAIR ? "review_fix_conflict_limit_reached" : "review_fix_item_limit_reached";
        WorkItemEvent next = atLand ? WorkItemLifecycle.landHanded(item, "land_item_limit_reached")
                : WorkReviewFixLifecycle.handed(item, atReview, item.progress().execution());
        store.appendDecision(c, history, next, "auto-retry-limit:" + UUID.randomUUID());
        if (atLand) landLimited(c, next, limit);
        return new Outcome(200, next.reason(), limit, next);
    }

    /** The land view reads the reason and the limit from the latest row. */
    private static void landLimited(Connection c, WorkItemEvent item, String limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_land_effect SET reason=?,note=?,updated_at=now() WHERE state='handed' AND effect_id=(
                    SELECT effect_id FROM work_land_effect WHERE work_item_id=? AND generation=? ORDER BY created_at DESC,effect_id LIMIT 1)""")) {
            ps.setString(1, item.reason());
            ps.setString(2, limit);
            ps.setString(3, item.workItemId());
            ps.setLong(4, item.generation());
            ps.executeUpdate();
        }
    }

    private Outcome marked(Connection c, List<EventEnvelope> history, Try attempt) throws SQLException, IOException {
        Seen seen = attempt.seen();
        WorkItemEvent marked = WorkAutomaticRetry.marked(seen.item(), seen.change());
        store.appendDecision(c, history, marked, "auto-retry:" + marked.progress().execution().head() + ":"
                + seen.change().kind().name().toLowerCase(Locale.ROOT));
        WorkItemEvent next = switch (seen.change()) {
            case NEW_CONFLICT, LAND_CONFLICT, LAND_STATUS -> repairing(c, marked, attempt);
            case REVIEW_PASSED -> reviewPassed(c, marked, seen.reviewId());
            case LAND_CLEAR -> landAsked(c, marked, seen.item());
        };
        boolean goesOn = seen.change().kind() == Kind.REPAIR ? "build".equals(next.phase()) && "active".equals(next.workflowStatus())
                : "land".equals(next.phase()) && "waiting_approval".equals(next.workflowStatus())
                        && next.gate() != null && "OPEN".equals(next.gate().state());
        if (!goesOn) throw new NotStarted(next.reason());
        return new Outcome(200, next.reason(), next);
    }

    private WorkItemEvent repairing(Connection c, WorkItemEvent marked, Try attempt) throws SQLException, IOException {
        // A review that blocks is active already. Else the batch needs a review attempt, whose id is its own.
        if (!"active".equals(marked.workflowStatus())) reviewStarted(c, marked);
        LandState pullRequest = attempt.seen().look().pullRequest();
        if (attempt.seen().change() == Change.LAND_STATUS) {
            WorkReviewFixRows.Base base = new WorkReviewFixRows.Base(pullRequest.baseBranch(), pullRequest.baseSha(), "dirty".equals(pullRequest.mergeableState()));
            return reviewFixes.checks(c, store.history(marked.workItemId()), new WorkReviewCheckRepair(attempt.seen().reviewId(),
                    attempt.status().evidence(), attempt.sameModel(), base, WorkReviewCheckRepair.Cause.CHECKS_FAILED)).item();
        }
        Outcome repair = reviewFixes.startConflict(c, store.history(marked.workItemId()), new WorkReviewFixes.ConflictStart(
                attempt.seen().reviewId(), new WorkReviewFixRows.Base(pullRequest.baseBranch(), pullRequest.baseSha(), true), attempt.sameModel()));
        if (repair.status() != 200) throw new NotStarted(repair.reason());
        return repair.item();
    }

    /** The review phase starts and completes on the review that is posted already, and land asks for its approval. */
    private WorkItemEvent reviewPassed(Connection c, WorkItemEvent marked, String reviewId) throws SQLException, IOException {
        WorkItemEvent started = reviewStarted(c, marked);
        WorkProgress reviewed = started.progress().finish(0, 0, 0).withExecution(started.progress().execution().reviewed(reviewId));
        WorkItemEvent completed = WorkItemLifecycle.state(started, "awaiting_input", "phase_completed", "PHASE_COMPLETED", started.gate(), reviewed);
        completed = transitions.decide(c, new WorkItemTransitions.Decision(store.history(started.workItemId()), completed,
                "phase-result:" + reviewed.attemptId()));
        return entered(c, completed.decision(completed.policyRevision(), completed.authority(), completed.policy(),
                WorkItemTransitions.nextPhase(completed.phase()), completed.workflowStatus(), completed.reason(), completed.milestone(),
                completed.gate(), completed.progress()));
    }

    private WorkItemEvent reviewStarted(Connection c, WorkItemEvent marked) throws SQLException, IOException {
        WorkItemEvent started = entered(c, marked);
        if (!"review".equals(started.phase()) || !"active".equals(started.workflowStatus())) throw new NotStarted(started.reason());
        return started;
    }

    private WorkItemEvent entered(Connection c, WorkItemEvent item) throws SQLException, IOException {
        List<EventEnvelope> history = store.history(item.workItemId());
        WorkItemEvent next = transitions.enterPrepared(c, history, item, false, clock.now(), WorkItemTransitions.entryMode(history),
                WorkArtifacts.Evidence.absent());
        return transitions.decide(c, new WorkItemTransitions.Decision(history, next, "auto-retry-transition:" + UUID.randomUUID()));
    }

    /**
     * The gate that Retry land opens, under the milestone of a gate that no person asked for.
     *
     * @param handed the item before its mark: only a hand-off can ask land again
     */
    private WorkItemEvent landAsked(Connection c, WorkItemEvent marked, WorkItemEvent handed) throws SQLException, IOException {
        List<EventEnvelope> history = store.history(marked.workItemId());
        WorkItemEvent next = WorkItemLifecycle.retryLandGate(handed, marked,
                new WorkItemLifecycle.GateOpening(history.size(), clock.now(), UUID.randomUUID())).withMilestone("GATE_OPENED");
        store.appendDecision(c, history, next, "auto-retry-gate:" + next.gate().id());
        return next;
    }
}
