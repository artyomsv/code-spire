package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** Records the outcome of the previous push before the next request or hand-off ends its span. */
final class WorkReviewFixPush {
    private WorkReviewFixPush() {}

    /** Caller holds the item and review locks and has validated the skip against the latest delivered head. */
    static boolean ciFailed(Connection c, List<WorkItemEvent> facts, String reviewId) throws SQLException {
        return finish(c, facts, reviewId, null);
    }

    /** Only a posted review supplies a remaining count. Both outcomes must name the request's actual delivery. */
    static boolean finish(Connection c, List<WorkItemEvent> facts, String reviewId, Integer remaining) throws SQLException {
        if (!WorkReviewFixLifecycle.inProgress(facts)) return false;
        WorkItemEvent item = facts.getLast();
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        WorkExecution pushed = item.progress().execution();
        WorkExecution base = request.progress().execution();
        if (!"review".equals(item.phase()) || !item.workItemId().equals(request.workItemId())
                || pushed == null || pushed.pullRequest() == null
                || base == null || base.pullRequest() == null || base.pullRequest().number() != pushed.pullRequest().number()
                || pushed.head().equals(base.head())) return false;
        WorkItemEvent delivery = facts.reversed().stream().takeWhile(event -> event != request)
                .filter(event -> event.generation() == item.generation() && "deliver".equals(event.phase())
                        && "PHASE_COMPLETED".equals(event.milestone())).findFirst().orElse(null);
        if (delivery == null || !pushed.equals(delivery.progress().execution())) return false;
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET state=?, fixed_head=?, still_open=?, updated_at=now()
                 WHERE fix_id=? AND work_item_id=? AND generation=? AND review_id=? AND pr_number=?
                   AND reviewed_head=? AND state='fixing'
                """)) {
            ps.setString(1, remaining == null ? "ci_failed" : "done");
            ps.setString(2, pushed.head());
            ps.setObject(3, remaining);
            ps.setObject(4, request.progress().attemptId());
            ps.setString(5, item.workItemId());
            ps.setLong(6, item.generation());
            ps.setString(7, reviewId);
            ps.setLong(8, pushed.pullRequest().number());
            ps.setString(9, base.head());
            return ps.executeUpdate() == 1;
        }
    }
}
