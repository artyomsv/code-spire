package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkStepLifecycle;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** A Recheck of a completed checks-left build. Keep the old head occupied through the unlocked forge reads. */
@ApplicationScoped
class WorkReviewRecheck {
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReviewRecheckProof proof;
    @Inject WorkItemTransitions transitions;
    @Inject WorkClock clock;

    /**
     * Why a recheck may not continue this item: it stopped or is running, so only readmission may; or land handed it
     * over, where only Retry land goes on, with a note and the verified head (A3). Null when it may.
     */
    static Outcome refusal(WorkItemEvent item) {
        if (WorkReviewRecheckHistory.left(item)) return new Outcome(409, "work_item_changed", item);
        if (Set.of("active", "waiting_approval", "not_eligible", "stopped", "failed", "retired", "suspended", "completed")
                .contains(item.workflowStatus()))
            return new Outcome(409, "explicit_readmission_required", item);
        if (WorkItemLifecycle.landHandedOver(item)) return new Outcome(409, "retry_land_required", item);
        // A plan whose every step was empty has nothing left to build: a recheck would start a step past its end.
        if (WorkStepLifecycle.NO_CHANGE.equals(item.reason())) return new Outcome(409, "explicit_readmission_required", item);
        return null;
    }

    Outcome resume(WorkItemEvent seen, long revision, WorkItemTransitions.Observation observed) {
        return transitions.underLock(seen.workItemId(), (c, history, item) -> {
            if (revision != history.size() || !seen.equals(item)) return new Outcome(409, "work_item_changed", item);
            if (!transitions.current(c, observed) || observed.evidence().failure() != null
                    || observed.artifacts().failure() != null || item.preparation() == null || !item.preparation().equals(observed.preparation()))
                return new Outcome(503, "authority_changed_during_read", item);
            return restart(c, history, observed);
        });
    }

    /**
     * Starts the review again, for the repair of the checks that were left. The caller holds the item lock and has compared
     * the revision, the authority and the preparation with what it read.
     */
    Outcome restart(Connection c, List<EventEnvelope> history, WorkItemTransitions.Observation observed) throws SQLException, IOException {
        WorkItemEvent item = WorkReviewRecheckHistory.last(history);
        WorkItemEvent checked = item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                transitions.select(observed, item), item.phase(), item.workflowStatus(), item.reason(),
                "POLICY_CHECKED", item.gate(), item.progress());
        if (!WorkReview.reviewAuto(checked)) return new Outcome(409, "review_fix_not_auto", item);
        String limit = checked.progress().limitReached(checked.policy().limits(), "review");
        if (limit != null) return new Outcome(409, "review_fix_item_limit_reached", limit, item);
        WorkItemEvent next = transitions.enterPrepared(c, history, checked, false, clock.now(),
                WorkItemTransitions.entryMode(history), observed.artifacts());
        Authorized start = authorize(c, history, new Command(observed, next));
        if (start == null) return new Outcome(409, "review_fix_already_made", item);
        // Asked only now: a review that passed since the hand-off needs no repair, so a used-up count must not hold it.
        if (start.needsRepair() && checked.repairLimitReached() != null)
            return new Outcome(409, "review_fix_item_limit_reached", checked.repairLimitReached(), item);
        WorkItemEvent started = transitions.decide(c, new WorkItemTransitions.Decision(history, next, start.cause()));
        return new Outcome(200, started.reason(), started);
    }

    private record Command(WorkItemTransitions.Observation observed, WorkItemEvent next) {}

    /** @param needsRepair the review of the head cannot pass as it stands, so a build comes next */
    private record Authorized(String cause, boolean needsRepair) {}

    /** Correlate only this explicit review start with the revision it consumed and the skipped review it saw. */
    private Authorized authorize(Connection c, List<EventEnvelope> history, Command command) throws SQLException {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemTransitions.Observation observed = command.observed();
        WorkItemEvent next = command.next();
        WorkItemEvent item = facts.getLast();
        WorkExecution execution = item.progress().execution();
        if (!"PHASE_STARTED".equals(next.milestone()) || !"review".equals(next.phase()) || !WorkReview.reviewAuto(next)
                || execution == null || execution.pullRequest() == null || !execution.equals(next.progress().execution())
                || !item.repositoryId().equals(observed.source().repositoryId())
                || !item.authority().sameDecisionAuthority(next.authority())) return null;
        String review = ReviewIds.reviewId(observed.source().repository(), execution.pullRequest().number());
        WorkReviewFixRows.lock(c, review);
        WorkReviewStatusReader.Observation status = statuses.locked(c, item);
        if (!review.equals(status.review()) || !status.open()) return null;
        // A review that waits on a conflict is no second build for the same checks: the sweep decides the conflict.
        if (status.reason() == null || WorkReviewStatusReader.CONFLICT.equals(status.reason()))
            return new Authorized("review-resume:" + next.progress().attemptId(), status.reason() != null);
        if (!"review_skipped".equals(status.reason())
                || status.runToken() == null || status.round() < 1 || WorkReviewFixRows.manualFixHolds(c, review)
                || proof.verify(c, history, review) == null) return null;
        return new Authorized(correlation(facts.size(), status), true);
    }

    private static String correlation(int revision, WorkReviewStatusReader.Observation status) {
        return "checks-recheck:" + revision + ":" + status.round() + ":" + WorkPreparation.digest(status.runToken());
    }

    record Placement(WorkReviewCheckRepair.Place place, UUID prior) {}

    /** A proven Recheck owns the sole occupied slot (V162). Keep it locked until the build can begin. */
    Placement place(Connection c, List<EventEnvelope> history, WorkReviewCheckRepair repair) throws SQLException {
        WorkItemEvent item = WorkReviewRecheckHistory.last(history);
        String head = item.progress().execution().head();
        if (repair.externalOnly()) return new Placement(WorkReviewCheckRepair.Place.HELD, null);
        if (!repair.conflicts() && WorkReviewRecheckHistory.start(history) >= 0) {
            UUID prior = replacement(c, history, repair);
            if (prior == null) return new Placement(WorkReviewCheckRepair.Place.HELD, null);
            if (WorkReviewFixHeads.replacedByConflict(c, item, head)) return new Placement(WorkReviewCheckRepair.Place.MADE, null);
            return new Placement(WorkReviewCheckRepair.Place.FREE, prior);
        }
        WorkReviewFixHeads.release(c, item, head);
        if (!WorkReviewFixHeads.usedFor(c, item, head, repair.base())) return new Placement(WorkReviewCheckRepair.Place.FREE, null);
        return new Placement(repair.conflicts() && WorkReviewFixHeads.merged(c, item, head, repair.base().tip())
                ? WorkReviewCheckRepair.Place.TRIED : WorkReviewCheckRepair.Place.MADE, null);
    }

    /**
     * Called under the item, review round and manual-fix locks, after the ordinary fresh gate decision. Asked only for a
     * repair without a conflict: it proves that a second build may repair the same checks, and a conflict is another cause.
     */
    private UUID replacement(Connection c, List<EventEnvelope> history, WorkReviewCheckRepair repair) throws SQLException {
        int start = WorkReviewRecheckHistory.start(history);
        if (start < 1) return null;
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemEvent current = facts.getLast();
        EventEnvelope event = history.get(start);
        // The start counted a policy save and a raise after the hand-off, so its correlation is compared before they are dropped.
        int revision = WorkReviewRecheckHistory.revisionBefore(history, start);
        if (revision == 0) return null;
        List<EventEnvelope> place = WorkReviewRecheckHistory.handed(history.subList(0, revision));
        WorkItemEvent handed = WorkReviewRecheckHistory.last(place);
        WorkReviewStatusReader.Observation status = statuses.locked(c, current);
        if (!WorkReviewRecheckHistory.candidate(handed) || !WorkReview.sameAttempt(facts.get(start), current) || !activeReview(c, current)
                || !sameBinding(handed, current)
                || status.runToken() == null || !event.correlationId().equals(correlation(revision, status))
                || !repair.reviewId().equals(status.review()) || !"review_skipped".equals(status.reason()) || !status.open()
                || !repair.checksLocated()
                || current.repairLimitReached() != null) return null;
        return proof.verify(c, place, repair.reviewId());
    }

    private static boolean sameBinding(WorkItemEvent handed, WorkItemEvent current) {
        return handed.generation() == current.generation() && handed.repositoryId().equals(current.repositoryId())
                && handed.sourceId().equals(current.sourceId()) && handed.authority().sameDecisionAuthority(current.authority())
                && handed.preparation() != null && handed.preparation().equals(current.preparation())
                && handed.control() != null && current.control() != null && handed.control().branch() != null
                && handed.control().branch().equals(current.control().branch())
                && handed.progress().execution().equals(current.progress().execution());
    }

    static boolean supersede(Connection c, UUID fix) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET superseded=true,updated_at=now()
                 WHERE fix_id=? AND state='handed' AND reason='review_fix_checks_left' AND NOT superseded
                """)) {
            ps.setObject(1, fix);
            return ps.executeUpdate() == 1;
        }
    }

    private static boolean activeReview(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_phase_attempt WHERE id=? AND work_item_id=? AND generation=?
                  AND phase='review' AND state='started' FOR UPDATE
                """)) {
            ps.setObject(1, item.progress().attemptId());
            ps.setString(2, item.workItemId());
            ps.setLong(3, item.generation());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
