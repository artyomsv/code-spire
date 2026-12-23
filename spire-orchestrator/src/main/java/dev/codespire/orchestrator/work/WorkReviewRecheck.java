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
class WorkReviewRecheck {
    @Inject LegacyReviewRefusal refusals;

    private static final Set<String> LIMITS = Set.of("review_fix_item_limit_reached", "review_fix_conflict_limit_reached");
    private static final Set<String> FAILURES = Set.of("review_fix_conflict_run_failed", "review_fix_run_failed",
            "review_fix_publication_failed", "review_fix_forge_refused");

    static boolean legacy(WorkItemEvent item) {
        return "review_fix_stopped".equals(item.reason())
                && WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone())
                && "deliver".equals(item.progress().attemptPhase());
    }

    WorkItemTransitions.Outcome prepare(Connection c, List<WorkItemEvent> facts,
            WorkItemTransitions.Observation observed, WorkItemEvent next, boolean unchanged) throws SQLException {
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
        Boolean mergesBase = matchingBatch(c, item, review, fix);
        if (mergesBase == null) {
            // A cap reached before review started has no review attempt or batch of its own.
            if (limit && "policy_cap_reached".equals(next.reason())) return conflict(item, item.reason());
            return null;
        }
        String run = null;
        if (!limit) {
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
                if (!unchanged) return conflict(item, "publication_unavailable");
            } else if (!unpublished(c, item, dispatch.control(), fix)) return null;
            run = dispatch.control().runId();
            for (var previous : claims.subList(1, claims.size())) {
                if (previous.control() == null || competing(c, previous.control().runId())) return null;
            }
        }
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
        if (!limit) WorkRunHoldOutbox.withdraw(c, item.workItemId(), run, item.progress().attemptId());
        if (capped) {
            String reason = mergesBase ? "review_fix_conflict_limit_reached" : "review_fix_item_limit_reached";
            return new WorkItemTransitions.Outcome(200, reason, next.progress().limitReachedKeepingExecution(next.policy().limits()),
                    WorkReviewFixLifecycle.handed(next, reason, reviewed));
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

    private static Boolean matchingBatch(Connection c, WorkItemEvent item, String review, UUID fix) throws SQLException {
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
    private static boolean unpublished(Connection c, WorkItemEvent item, WorkControl dispatch, UUID fix) throws SQLException {
        boolean gate;
        try (var ps = c.prepareStatement("""
                SELECT r.status, r.failure_cause, r.ended_at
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
                if (!gate && !"awaiting_delivery".equals(status) && !"cancelled".equals(status)) return false;
            }
        }
        boolean build = "build".equals(item.progress().attemptPhase());
        boolean current = false;
        try (var ps = c.prepareStatement("""
                SELECT attempt_id, parked_fix_id, state, work_item_id, generation, reason, request IS NOT NULL
                  FROM work_delivery_effect WHERE run_id=? FOR UPDATE
                """)) {
            ps.setString(1, dispatch.runId());
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (build || !"refused".equals(rs.getString(3)) || !item.workItemId().equals(rs.getString(4))
                            || item.generation() != rs.getLong(5) || rs.getBoolean(7)) return false;
                    boolean latest = item.progress().attemptId().equals(rs.getObject(1));
                    if (latest) current = true;
                    if (latest && gate && "publication_failed".equals(rs.getString(6))
                            && "review_fix_publication_failed".equals(item.reason())) continue;
                    if (latest && !"review_fix_forge_refused".equals(item.reason())) return false;
                    if (!fix.equals(rs.getObject(2)) || !"review_fix_forge_refused".equals(rs.getString(6))) return false;
                }
            }
        }
        return build ? gate && item.progress().attemptId().equals(dispatch.build().buildAttemptId())
                : current && "deliver".equals(item.progress().attemptPhase());
    }
}
