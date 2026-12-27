package dev.codespire.orchestrator.work;

<<<<<<< HEAD
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Explicit Recheck only. The item revision is locked until the new review attempt commits. */
@ApplicationScoped
class WorkReviewRecheck {
    @Inject LegacyReviewRefusal refusals;

    private static final Set<String> LIMITS = Set.of("review_fix_item_limit_reached", "review_fix_conflict_limit_reached");
    private static final Set<String> FAILURES = Set.of("review_fix_conflict_run_failed", "review_fix_run_failed",
            "review_fix_publication_failed", "review_fix_forge_refused",
            WorkReviewFixRefusal.MERGE_MISSING, WorkReviewFixRefusal.PROTECTED_PATHS);

    static boolean legacy(WorkItemEvent item) {
        return "review_fix_stopped".equals(item.reason())
                && WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone())
                && "deliver".equals(item.progress().attemptPhase());
    }

    @Inject WorkDelivery deliveries;

    record Evidence(List<WorkItemEvent> facts, WorkItemTransitions.Observation observed, WorkItemEvent next,
                    boolean unchanged) {}
    private record Batch(WorkItemEvent item, String review, UUID fix) {}
    private record Round(Batch batch, String run, boolean mergesBase) {}
    private record Dispatch(WorkItemEvent item, WorkControl control, UUID fix) {}

    static boolean unchanged(WorkItemEvent seen, WorkItemTransitions.Observation observed, WorkLandReads forge) {
        return seen != null && legacy(seen) && observed.evidence().failure() == null
                && forge.reviewedHeadUnchanged(seen, observed.source());
    }

    record Transition(List<dev.codespire.contract.event.EventEnvelope> history, WorkItemStore store, long revision) {}

    WorkItemTransitions.Outcome transition(Connection c, Transition transition, Evidence evidence)
            throws SQLException, java.io.IOException {
        var item = evidence.facts().getLast();
        if (!WorkReviewFixLifecycle.handedOver(item)
                || !WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone())) return null;
        var outcome = prepare(c, evidence);
        if (outcome != null && outcome.status() == 200)
            transition.store().appendDecision(c, transition.history(), outcome.item(), "review-recheck-limit:" + transition.revision());
        return outcome;
    }

    private WorkItemTransitions.Outcome prepare(Connection c, Evidence evidence) throws SQLException {
        var facts = evidence.facts();
        var observed = evidence.observed();
        var next = evidence.next();
        var item = facts.getLast();
        boolean limit = LIMITS.contains(item.reason());
        if (!limit && !legacy(item) && !FAILURES.contains(item.reason())) return null;
        var reviewed = item.progress().execution();
        if (reviewed == null || reviewed.pullRequest() == null || !"completed".equals(item.progress().attemptState())) return null;
        var request = limit ? item : WorkReviewFixLifecycle.request(facts);
        if (request == null || !reviewed.equals(request.progress().execution())) return null;
        UUID fix = request.progress().attemptId();
        String review = ReviewIds.reviewId(observed.source().repository(), reviewed.pullRequest().number());
        WorkReviewFixRows.lock(c, review);
        if (unsettled(c, item.workItemId())) return conflict(item, "publication_unavailable");
        Boolean mergesBase = matchingBatch(c, new Batch(item, review, fix));
        if (mergesBase == null) {
            // A cap reached before review started has no review attempt or batch of its own.
            if (limit && "policy_cap_reached".equals(next.reason())) return conflict(item, item.reason());
            return null;
        }
        if (!mergesBase && (WorkReviewFixRefusal.PROTECTED_PATHS.equals(item.reason())
                || WorkReviewFixRefusal.MERGE_MISSING.equals(item.reason()))) return null;
        String run = limit ? null : eligibleRun(c, facts, request);
        if (!limit && run == null) return null;
        if (legacy(item) && !evidence.unchanged()) return conflict(item, "publication_unavailable");
        return supersede(c, new Round(new Batch(item, review, fix), run, mergesBase), next);
    }

    private String eligibleRun(Connection c, List<WorkItemEvent> facts, WorkItemEvent request) throws SQLException {
        var item = facts.getLast();
        var fix = request.progress().attemptId();
        var span = facts.reversed().stream().takeWhile(event -> event != request).toList();
        if (span.stream().anyMatch(event -> "deliver".equals(event.phase())
                && "PHASE_COMPLETED".equals(event.milestone()))) return null;
        var claims = span.stream().filter(event -> "BUILD_DISPATCH_CLAIMED".equals(event.milestone())).toList();
        if (claims.isEmpty()) return null;
        var dispatch = claims.getFirst();
        if (dispatch.control() == null || dispatch.control().build() == null
                || !dispatch.progress().attemptId().equals(dispatch.control().build().buildAttemptId())) return null;
        if (legacy(item)) {
            if (!refusals.matches(c, new LegacyReviewRefusal.Evidence(span, request, dispatch.control()))) return null;
        } else if (!unpublished(c, new Dispatch(item, dispatch.control(), fix))) return null;
        String run = dispatch.control().runId();
        for (var previous : claims.subList(1, claims.size())) {
            if (previous.control() == null || competing(c, previous.control().runId())) return null;
        }
        return run;
    }

    private WorkItemTransitions.Outcome supersede(Connection c, Round round, WorkItemEvent next) throws SQLException {
        var item = round.batch().item();
        var review = round.batch().review();
        var fix = round.batch().fix();
        // Keep a reusable hand-off intact if the authority read failed or review cannot start.
        boolean capped = "policy_cap_reached".equals(next.reason());
        if ((!capped && !"PHASE_STARTED".equals(next.milestone())) || !WorkReview.reviewAuto(next)
                || !item.authority().sameDecisionAuthority(next.authority())) return conflict(item, next.reason());
        WorkReviewFixRows.withdrawStale(c, review);
        if (WorkReviewFixRows.manualFixLive(c, review)) return conflict(item, WorkReviewFixes.MANUAL_FIX_RUNNING);
        try (var ps = c.prepareStatement("""
                UPDATE work_review_fix SET superseded=true,updated_at=now()
                 WHERE fix_id=? AND state='handed' AND NOT superseded
                """)) {
            ps.setObject(1, fix);
            if (ps.executeUpdate() != 1) throw new SQLException("Lost locked review hand-off");
        }
        if (round.run() != null) WorkRunHoldOutbox.withdraw(c, new WorkRunHoldOutbox.Retirement(
                item.workItemId(), round.run(), item.progress().attemptId()));
        if (capped) {
            String reason = round.mergesBase() ? "review_fix_conflict_limit_reached" : "review_fix_item_limit_reached";
            return new WorkItemTransitions.Outcome(200, reason, next.progress().limitReachedKeepingExecution(next.policy().limits()),
                    WorkReviewFixLifecycle.handed(next, reason, item.progress().execution()));
        }
        return null;
    }

    private static WorkItemTransitions.Outcome conflict(WorkItemEvent item, String reason) {
        return new WorkItemTransitions.Outcome(409, reason, item);
    }

    private static boolean competing(Connection c, String run) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT 1 FROM factory_run r WHERE r.run_id=? AND r.pushed_ref IS NULL
                   AND r.status IN ('failed','cancelled','push_gate_refused','awaiting_delivery')
                   AND NOT EXISTS (SELECT 1 FROM work_delivery_effect d WHERE d.run_id=r.run_id) FOR UPDATE
                """)) {
            ps.setString(1, run);
            try (var rs = ps.executeQuery()) { return !rs.next(); }
        }
    }

    private static boolean unsettled(Connection c, String id) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT 1 FROM work_delivery_effect WHERE work_item_id=? AND state NOT IN ('delivered','refused')
                """)) {
            ps.setString(1, id);
            try (var rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static Boolean matchingBatch(Connection c, Batch batch) throws SQLException {
        var item = batch.item();
        var review = batch.review();
        var fix = batch.fix();
        try (var ps = c.prepareStatement("""
                SELECT base_tip IS NOT NULL FROM work_review_fix
                 WHERE fix_id=? AND work_item_id=? AND generation=? AND reviewed_head=? AND pr_number=? AND review_id=?
                   AND reason=? AND state='handed' AND fixed_head IS NULL AND NOT superseded FOR UPDATE
                """)) {
            ps.setObject(1, fix);
            ps.setString(2, item.workItemId());
            ps.setLong(3, item.generation());
            ps.setString(4, item.progress().execution().head());
            ps.setLong(5, item.progress().execution().pullRequest().number());
            ps.setString(6, review);
            ps.setString(7, item.reason());
            try (var rs = ps.executeQuery()) { return rs.next() ? rs.getBoolean(1) : null; }
        }
    }

    /** A parked notification proves the worker observed the original lease after its last write.
     * A terminal gate refusal proves no write began. A generic rejection or expiry proves neither. */
    private boolean unpublished(Connection c, Dispatch evidence) throws SQLException {
        var item = evidence.item();
        var dispatch = evidence.control();
        boolean gate;
        boolean confirmed;
        try (var ps = c.prepareStatement("""
                SELECT r.status, r.failure_cause, r.ended_at, r.unpublished_attempt_id
                  FROM work_run_effect e JOIN factory_run r ON r.run_id=e.run_id
                   AND r.work_phase_attempt_id=e.attempt_id AND r.work_item_id=e.work_item_id
                 WHERE e.work_item_id=? AND e.generation=? AND e.attempt_id=? AND e.run_id=?
                   AND r.pushed_ref IS NULL AND r.branch=? AND e.preparation_binding=? FOR UPDATE OF r
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setObject(3, dispatch.build().buildAttemptId());
            ps.setString(4, dispatch.runId());
            ps.setString(5, dispatch.branch());
            ps.setString(6, dispatch.build().preparationBinding());
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                String status = rs.getString(1);
                gate = rs.getTimestamp(3) != null && ("push_gate_refused".equals(status)
                        || "failed".equals(status) && "GATE_REFUSED".equals(rs.getString(2)));
                // A failed conflict build never reached publication. deliveriesAgree also requires no delivery row.
                if ("build".equals(item.progress().attemptPhase()) && "review_fix_conflict_run_failed".equals(item.reason())
                        && "failed".equals(status) && rs.getTimestamp(3) != null) gate = true;
                if (rs.getObject(4) != null && !item.progress().attemptId().equals(rs.getObject(4))) return false;
                confirmed = "failed".equals(status) && rs.getTimestamp(3) != null
                        && item.progress().attemptId().equals(rs.getObject(4));
                if (!gate && !confirmed && !"awaiting_delivery".equals(status) && !"cancelled".equals(status)) return false;
            }
        }
        return deliveriesAgree(c, evidence, new Proof(gate, confirmed));
    }

    private record Proof(boolean gate, boolean confirmed) {}

    private boolean deliveriesAgree(Connection c, Dispatch evidence, Proof proof) throws SQLException {
        var item = evidence.item();
        var dispatch = evidence.control();
        boolean build = "build".equals(item.progress().attemptPhase());
        boolean current = false;
        var parked = new java.util.HashSet<UUID>();
        UUID predecessor = null;
        try (var ps = c.prepareStatement("""
                SELECT attempt_id, parked_fix_id, state, work_item_id, generation, reason, request IS NOT NULL, permit IS NULL
                  FROM work_delivery_effect WHERE run_id=? FOR UPDATE
                """)) {
            ps.setString(1, dispatch.runId());
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (build) return false;
                    boolean latest = item.progress().attemptId().equals(rs.getObject(1));
                    current |= latest;
                    switch (delivery(rs, evidence, proof)) {
                        case COMPETING -> { return false; }
                        case PARKED -> parked.add(rs.getObject(1, UUID.class));
                        case LOST -> {
                            predecessor = lostPredecessor(c, evidence);
                            if (predecessor == null) return false;
                        }
                        case UNPUBLISHED -> { }
                    }
                }
            }
        }
        if (predecessor != null && !parked.contains(predecessor)) return false;
        return build ? proof.gate() && item.progress().attemptId().equals(dispatch.build().buildAttemptId())
                : current && "deliver".equals(item.progress().attemptPhase());
    }

    private enum Delivery { COMPETING, PARKED, LOST, UNPUBLISHED }

    private Delivery delivery(java.sql.ResultSet row, Dispatch evidence, Proof proof) throws SQLException {
        var item = evidence.item();
        if (!"refused".equals(row.getString(3)) || !item.workItemId().equals(row.getString(4))
                || item.generation() != row.getLong(5) || row.getBoolean(7)) return Delivery.COMPETING;
        String reason = row.getString(6);
        boolean latest = item.progress().attemptId().equals(row.getObject(1));
        if (latest && row.getObject(2) == null) {
            boolean failed = "review_fix_publication_failed".equals(item.reason());
            if ("publication_failed".equals(reason))
                return proof.confirmed() || proof.gate() && failed ? Delivery.UNPUBLISHED : Delivery.COMPETING;
            if (!failed) return Delivery.COMPETING;
            if ("checkpoint_lost".equals(reason)) return row.getBoolean(8) ? Delivery.COMPETING : Delivery.LOST;
            return row.getBoolean(8) ? Delivery.UNPUBLISHED : Delivery.COMPETING;
        }
        if (latest && !"review_fix_forge_refused".equals(item.reason())) return Delivery.COMPETING;
        return evidence.fix().equals(row.getObject(2)) && "review_fix_forge_refused".equals(reason)
                ? Delivery.PARKED : Delivery.COMPETING;
    }

    private UUID lostPredecessor(Connection c, Dispatch evidence) throws SQLException {
        var item = evidence.item();
        var attempt = item.progress().attemptId();
        try {
            var retry = deliveries.storedCommand(c, attempt);
            if (retry == null || !retry.runId().equals(evidence.control().runId())) return null;
            var permit = retry.permit();
            if (!permit.reviewFix() || !attempt.equals(permit.deliveryAttemptId()) || permit.parkedAttemptId() == null
                    || !permit.work().equals(evidence.control().build())
                    || !permit.expectedRemoteHead().equals(item.progress().execution().head())) return null;
            var old = deliveries.storedCommand(c, permit.parkedAttemptId());
            return old != null && old.runId().equals(retry.runId()) && old.permit().reviewFix()
                    && old.permit().deliveryAttemptId().equals(permit.parkedAttemptId())
                    && old.permit().work().equals(permit.work()) && old.permit().head().equals(permit.head())
                    && old.permit().expectedRemoteHead().equals(permit.expectedRemoteHead())
                    && java.util.Objects.equals(old.permit().mergedBaseTip(), permit.mergedBaseTip())
                    ? permit.parkedAttemptId() : null;
        } catch (java.io.IOException unreadable) { return null; }
=======
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.contract.work.WorkStepLifecycle;
import dev.codespire.encryption.EncryptionService;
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
    @Inject WorkReviewFixRows rows;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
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
                || proof(c, history, review) == null) return null;
        return new Authorized(correlation(facts.size(), status), true);
    }

    private static String correlation(int revision, WorkReviewStatusReader.Observation status) {
        return "checks-recheck:" + revision + ":" + status.round() + ":" + WorkPreparation.digest(status.runToken());
    }

    /**
     * Called under the item, review round and manual-fix locks, after the ordinary fresh gate decision. Asked only for a
     * repair without a conflict: it proves that a second build may repair the same checks, and a conflict is another cause.
     */
    boolean replace(Connection c, List<EventEnvelope> history, WorkReviewCheckRepair repair) throws SQLException {
        int start = WorkReviewRecheckHistory.start(history);
        if (start < 0) return true;
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemEvent current = facts.getLast();
        EventEnvelope event = history.get(start);
        // The start counted a policy save and a raise after the hand-off, so its correlation is compared before they are dropped.
        int revision = WorkReviewRecheckHistory.revisionBefore(history, start);
        if (revision == 0) return false;
        List<EventEnvelope> place = WorkReviewRecheckHistory.handed(history.subList(0, revision));
        WorkItemEvent handed = WorkReviewRecheckHistory.last(place);
        WorkReviewStatusReader.Observation status = statuses.locked(c, current);
        if (!WorkReviewRecheckHistory.candidate(handed) || !WorkReview.sameAttempt(facts.get(start), current) || !activeReview(c, current)
                || !handed.progress().execution().equals(current.progress().execution())
                || !handed.authority().sameDecisionAuthority(current.authority())
                || status.runToken() == null || !event.correlationId().equals(correlation(revision, status))
                || !repair.reviewId().equals(status.review()) || !"review_skipped".equals(status.reason()) || !status.open()
                || !repair.checksLocated()
                || current.repairLimitReached() != null) return false;
        UUID fix = proof(c, place, repair.reviewId());
        return fix != null && supersede(c, fix);
    }

    private static boolean supersede(Connection c, UUID fix) throws SQLException {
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

    private UUID proof(Connection c, List<EventEnvelope> history, String review) throws SQLException {
        List<WorkItemEvent> facts = WorkReviewRecheckHistory.original(history);
        if (facts.isEmpty()) return null;
        WorkItemEvent item = facts.getLast();
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        WorkProgress progress = item.progress();
        if (request == null || progress.attemptId() == null || !"review".equals(request.progress().attemptPhase())
                || !"completed".equals(request.progress().attemptState())
                || !"build".equals(progress.attemptPhase()) || !"completed".equals(progress.attemptState())
                || !WorkReview.reviewAuto(item) || !progress.execution().equals(request.progress().execution())
                || !request.authority().sameDecisionAuthority(item.authority()) || request.control() == null
                || item.preparation() == null || !item.preparation().equals(request.preparation())) return null;
        List<WorkItemEvent> span = facts.reversed().stream().skip(1).takeWhile(e -> e != request).toList();
        if (span.stream().anyMatch(e -> !"build".equals(e.phase()) || WorkReviewFixLifecycle.ends(e))) return null;
        List<WorkItemEvent> claims = span.stream().filter(e -> "BUILD_DISPATCH_CLAIMED".equals(e.milestone())).toList();
        if (claims.size() != 1) return null;
        WorkItemEvent claim = claims.getFirst();
        WorkControl dispatch = claim.control();
        if (dispatch == null || dispatch.branch() == null || dispatch.build() == null || !dispatch.equals(item.control())
                || !progress.execution().equals(claim.progress().execution()) || !item.preparation().equals(claim.preparation())
                || !progress.attemptId().equals(claim.progress().attemptId())
                || !progress.attemptId().equals(dispatch.build().buildAttemptId())
                || !item.workItemId().equals(dispatch.build().workItemId()) || item.generation() != dispatch.build().generation()
                || !item.preparation().binding().equals(dispatch.build().preparationBinding())
                || !dispatch.branch().equals(request.control().branch())) return null;
        UUID fix = request.progress().attemptId();
        return held(c, new Batch(item, review, fix, dispatch)) ? fix : null;
    }

    private record Batch(WorkItemEvent item, String review, UUID fix, WorkControl dispatch) {}

    private static final String HELD = """
                SELECT f.left_targets,f.target_count,e.ready_payload,e.result_payload,r.checkpoint_head,r.status
                  FROM work_review_fix f
                  JOIN work_run_effect e USING (work_item_id,generation)
                  JOIN work_phase_attempt a ON a.id=e.attempt_id AND a.work_item_id=e.work_item_id AND a.generation=e.generation
                  JOIN work_phase_attempt original ON original.id=f.fix_id AND original.work_item_id=f.work_item_id
                       AND original.generation=f.generation AND original.phase='review' AND original.state='completed'
                  JOIN factory_run r ON r.run_id=e.run_id AND r.work_phase_attempt_id=a.id AND r.work_item_id=e.work_item_id
                  JOIN work_run_hold_outbox h ON h.run_id=e.run_id AND h.build_attempt_id=a.id
                       AND h.work_item_id=e.work_item_id AND h.generation=e.generation AND h.preparation_binding=e.preparation_binding
                 WHERE f.fix_id=? AND f.work_item_id=? AND f.generation=? AND f.review_id=? AND f.pr_number=? AND f.reviewed_head=?
                   AND f.state='handed' AND NOT f.superseded AND f.reason='review_fix_checks_left' AND f.left_targets IS NOT NULL
                   AND f.fixed_head IS NULL AND f.target_kind='checks' AND f.base_tip IS NULL
                   AND NOT EXISTS (SELECT FROM factory_run other WHERE other.run_id<>r.run_id AND other.started_at>=f.created_at
                       AND (other.work_item_id=f.work_item_id OR other.review_id=f.review_id AND other.kind='FIX')
                       AND (other.pushed_ref IS NOT NULL OR other.status IN ('queued','running','dispatch_uncertain','awaiting_delivery'))
                       AND NOT (other.kind='FIX' AND (""" + StaleManualFixes.STALE + """
                       )))
                   AND a.id=? AND a.phase='build' AND a.state='completed'
                   AND e.run_id=? AND e.preparation_binding=? AND e.state='sent' AND e.ready_processed AND e.ready_payload IS NOT NULL
                   AND r.branch=? AND r.repository_id=? AND r.base_commit=f.reviewed_head AND r.pushed_ref IS NULL
                   AND EXISTS (SELECT FROM review_status s WHERE s.review_id=f.review_id AND s.source_branch=r.branch
                       AND s.pr_id=f.pr_number AND s.repository_id=r.repository_id AND s.commit_sha=f.reviewed_head)
                   AND r.work_ready_at IS NOT NULL AND r.checkpoint_head IS NOT NULL
                   AND ((r.status='awaiting_delivery' AND e.result_payload IS NULL AND r.failure_cause IS NULL)
                     OR (r.status='cancelled' AND r.failure_cause='CANCELLED' AND e.result_processed AND e.result_payload IS NOT NULL))
                   AND NOT EXISTS (SELECT FROM work_delivery_effect d WHERE d.run_id=e.run_id
                       OR (d.work_item_id=e.work_item_id AND d.state NOT IN ('delivered','refused')))
                   AND NOT EXISTS (SELECT FROM work_review_fix other WHERE other.review_id=f.review_id AND other.state='fixing')
                   AND NOT EXISTS (SELECT FROM work_run_effect other WHERE other.work_item_id=e.work_item_id
                       AND other.generation=e.generation AND other.attempt_id<>a.id AND other.created_at>=f.created_at)
                 FOR UPDATE OF f,e,a,original,r,h
                """;

    private boolean held(Connection c, Batch batch) throws SQLException {
        WorkItemEvent item = batch.item();
        WorkControl dispatch = batch.dispatch();
        try (PreparedStatement ps = c.prepareStatement(HELD)) {
            ps.setObject(1, batch.fix());
            ps.setString(2, item.workItemId());
            ps.setLong(3, item.generation());
            ps.setString(4, batch.review());
            ps.setLong(5, item.progress().execution().pullRequest().number());
            ps.setString(6, item.progress().execution().head());
            ps.setObject(7, dispatch.build().buildAttemptId());
            ps.setString(8, dispatch.runId());
            ps.setString(9, dispatch.build().preparationBinding());
            ps.setString(10, dispatch.branch());
            ps.setObject(11, item.repositoryId());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && matches(rs, batch, rows.stored(c, batch.fix(), false));
            } catch (IOException | RuntimeException unreadable) {
                return false;
            }
        }
    }

    private boolean matches(ResultSet rs, Batch batch, WorkReviewFixRows.Stored stored) throws SQLException, IOException {
        UUID fix = batch.fix();
        WorkControl dispatch = batch.dispatch();
        List<WorkReviewFixPrompt.Left> left = mapper.readValue(encryption.decrypt(rs.getBytes(1), "work-review-fix-left:" + fix),
                new TypeReference<List<WorkReviewFixPrompt.Left>>() {});
        String run = dispatch.runId();
        if ("cancelled".equals(rs.getString(6))
                && (!(result(rs.getBytes(4), "work-run-result:" + run) instanceof RunResult.RunFailed failed)
                || !run.equals(failed.runId()) || !"CANCELLED".equals(failed.cause()))) return false;
        return result(rs.getBytes(3), "work-run-ready:" + run) instanceof RunResult.RunWorkReady ready
                && run.equals(ready.runId()) && dispatch.build().equals(ready.work()) && ready.head().equals(rs.getString(5))
                && stored.targets().size() == rs.getInt(2) && !left.isEmpty()
                && left.equals(WorkReviewFixPrompt.checksLeft(ready.stepSummary(), stored.targets().size()));
    }

    private RunResult result(byte[] payload, String binding) throws IOException {
        return mapper.readValue(encryption.decrypt(payload, binding), RunResult.class);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }
}
