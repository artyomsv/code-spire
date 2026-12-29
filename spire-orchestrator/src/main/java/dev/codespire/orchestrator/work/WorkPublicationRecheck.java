package dev.codespire.orchestrator.work;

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
class WorkPublicationRecheck {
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
    private record Dispatch(WorkItemEvent item, WorkControl control, UUID fix, String lease) {}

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
        if (!mergesBase && WorkReviewFixRefusal.MERGE_MISSING.equals(item.reason())) return null;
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
        } else if (!unpublished(c, new Dispatch(item, dispatch.control(), fix,
                WorkLandFixes.lease(facts, request, request.progress().execution().head())))) return null;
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
        if (WorkReviewFixRows.manualFixHolds(c, review)) return conflict(item, WorkReviewFixes.MANUAL_FIX_RUNNING);
        StaleManualFixes.withdraw(c, review);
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
            return new WorkItemTransitions.Outcome(200, reason, next.progress().limitReached(next.policy().limits(), "review"),
                    WorkReviewFixLifecycle.handed(next, reason, item.progress().execution()));
        }
        return null;
    }

    private static WorkItemTransitions.Outcome conflict(WorkItemEvent item, String reason) {
        return new WorkItemTransitions.Outcome(409, reason, item);
    }

    private static boolean competing(Connection c, String run) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT 1 FROM factory_run r WHERE r.run_id=? AND r.pushed_ref IS NULL AND (r.failure_facts::jsonb->>'pushed') IS DISTINCT FROM 'true'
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
        Proof proof;
        try (var ps = c.prepareStatement("""
                SELECT r.status, r.failure_cause, r.ended_at, r.unpublished_attempt_id
                  FROM work_run_effect e JOIN factory_run r ON r.run_id=e.run_id
                   AND r.work_phase_attempt_id=e.attempt_id AND r.work_item_id=e.work_item_id
                 WHERE e.work_item_id=? AND e.generation=? AND e.attempt_id=? AND e.run_id=?
                   AND r.pushed_ref IS NULL AND (r.failure_facts::jsonb->>'pushed') IS DISTINCT FROM 'true' AND r.branch=? AND e.preparation_binding=? FOR UPDATE OF r
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setObject(3, dispatch.build().buildAttemptId());
            ps.setString(4, dispatch.runId());
            ps.setString(5, dispatch.branch());
            ps.setString(6, dispatch.build().preparationBinding());
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                proof = runProof(rs, item);
            }
        }
        return proof != null && deliveriesAgree(c, evidence, proof);
    }

    private static Proof runProof(java.sql.ResultSet row, WorkItemEvent item) throws SQLException {
        String status = row.getString(1);
        boolean ended = row.getTimestamp(3) != null;
        boolean failed = "failed".equals(status) && ended;
        boolean gate = ended && "push_gate_refused".equals(status)
                || failed && "GATE_REFUSED".equals(row.getString(2));
        // A failed conflict build must also have no delivery row.
        if (failed && "build".equals(item.progress().attemptPhase())
                && "review_fix_conflict_run_failed".equals(item.reason())) gate = true;
        UUID attempt = row.getObject(4, UUID.class);
        if (attempt != null && !attempt.equals(item.progress().attemptId())) return null;
        boolean confirmed = failed && attempt != null;
        if (!gate && !confirmed && !"awaiting_delivery".equals(status) && !"cancelled".equals(status)) return null;
        return new Proof(gate, confirmed);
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
                    || !permit.expectedRemoteHead().equals(evidence.lease())) return null;
            var old = deliveries.storedCommand(c, permit.parkedAttemptId());
            return old != null && old.runId().equals(retry.runId()) && old.permit().reviewFix()
                    && old.permit().deliveryAttemptId().equals(permit.parkedAttemptId())
                    && old.permit().work().equals(permit.work()) && old.permit().head().equals(permit.head())
                    && old.permit().expectedRemoteHead().equals(permit.expectedRemoteHead())
                    && java.util.Objects.equals(old.permit().mergedBaseTip(), permit.mergedBaseTip())
                    ? permit.parkedAttemptId() : null;
        } catch (java.io.IOException unreadable) { return null; }
    }
}
