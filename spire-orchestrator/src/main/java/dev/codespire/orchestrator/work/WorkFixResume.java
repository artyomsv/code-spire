package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.work.*;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A fix retry owns the original request. Only the checkout and push lease move with the branch. */
@ApplicationScoped
class WorkFixResume {
    @Inject WorkLandFixes fixes;

    record Evidence(UUID request, String review, boolean batch, String digest, String refusal) {}

    private static Evidence refused(String reason) {
        return new Evidence(null, null, false, null, reason);
    }

    record Input(WorkItemTransitions.Observation observed, ResumeTargets.Targets targets) {}

    Evidence read(Connection c, List<EventEnvelope> history, Input input) throws SQLException {
        ResumeTargets.Targets targets = input.targets();
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemEvent item = facts.getLast();
        boolean batch = WorkReviewFixLifecycle.inProgress(facts);
        if (batch == WorkItemLifecycle.landFixInProgress(facts) || item.preparation() == null
                || targets.pullRequest() == null || item.control() == null
                || item.steps() != null && !item.steps().done()) return refused("fix_context_missing");
        String review = ReviewIds.reviewId(input.observed().source().repository(), targets.pullRequest().number());
        if (WorkReviewFixRows.manualFixLive(c, review)) return refused(WorkReviewFixes.MANUAL_FIX_RUNNING);
        if (competing(c, review, item.workItemId())) return refused("competing_fix");
        WorkItemEvent request = batch ? WorkReviewFixLifecycle.request(facts) : WorkLandFixes.request(facts);
        if (!matches(item, request, targets)) return refused("fix_context_missing");
        UUID id = request.progress().attemptId();
        if (batch && !interrupted(c, request, review)) return refused("fix_context_missing");
        try {
            WorkLandFixes.Fix fix = fixes.current(c, history).orElseThrow();
            WorkExecution held = item.progress().execution();
            if (!held.equals(request.progress().execution()) && !fix.runs().contains(held.runId()))
                return refused("fix_context_missing");
            if (!fix.effect().equals(id) || !item.preparation().baseBranch().equals(fix.baseBranch())
                    || fix.branch() == null || fix.branch().equals(fix.baseBranch()) || fix.payload() == null || fix.payload().isBlank())
                return refused("fix_context_missing");
            if (fix.baseTip() != null && !fix.baseTip().equals(targets.preparedBase().head()))
                return refused("prepared_base_changed");
            return new Evidence(id, review, batch, WorkPreparation.digest(fix.payload()), null);
        } catch (IllegalStateException | IllegalArgumentException invalid) {
            return refused("fix_context_missing");
        }
    }

    private static boolean matches(WorkItemEvent item, WorkItemEvent request, ResumeTargets.Targets targets) {
        WorkExecution original = request.progress().execution();
        return original != null && targets.pullRequest().equals(original.pullRequest())
                && request.control() != null && Objects.equals(request.control().branch(), item.control().branch())
                && item.preparation().equals(request.preparation()) && Objects.equals(item.steps(), request.steps())
                && item.workItemId().equals(original.build().workItemId()) && item.generation() == original.build().generation()
                && item.preparation().binding().equals(original.build().preparationBinding());
    }

    private static boolean competing(Connection c, String review, String item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_review_fix WHERE review_id=? AND state='fixing'
                UNION ALL SELECT 1 FROM work_item WHERE resumed_fix_review_id=? AND id<>?
                """)) {
            ps.setString(1, review);
            ps.setString(2, review);
            ps.setString(3, item);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static boolean interrupted(Connection c, WorkItemEvent request, String review) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_review_fix WHERE fix_id=? AND work_item_id=? AND generation=? AND review_id=?
                  AND pr_number=? AND reviewed_head=? AND state='handed' AND reason='human_takeover'
                  AND NOT superseded AND fixed_head IS NULL AND target_count>0
                """)) {
            ps.setObject(1, request.progress().attemptId());
            ps.setString(2, request.workItemId());
            ps.setLong(3, request.generation());
            ps.setString(4, review);
            ps.setLong(5, request.progress().execution().pullRequest().number());
            ps.setString(6, request.progress().execution().head());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static boolean reopen(Connection c, UUID request) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET state='fixing',reason=NULL,updated_at=now()
                 WHERE fix_id=? AND state='handed' AND reason='human_takeover' AND NOT superseded
                """)) {
            ps.setObject(1, request);
            return ps.executeUpdate() == 1;
        }
    }

    /** Last check before appending the decision. The item lock and /fix lock cover the whole transaction. */
    String claim(Connection c, List<EventEnvelope> history, WorkResumePreview.Checked checked) throws SQLException {
        Evidence expected = checked.fix();
        WorkReviewFixRows.lock(c, expected.review());
        Evidence current = read(c, history, new Input(checked.observation(), checked.preview().targets()));
        if (current.refusal() != null) return current.refusal();
        if (!expected.equals(current)) return "resume_preview_changed";
        if (current.batch()) return reopen(c, current.request()) ? null : "fix_context_missing";
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_item SET resumed_fix_review_id=? WHERE id=?")) {
            ps.setString(1, current.review());
            ps.setString(2, history.getLast().streamId());
            return ps.executeUpdate() == 1 ? null : "work_item_changed";
        }
    }
}
