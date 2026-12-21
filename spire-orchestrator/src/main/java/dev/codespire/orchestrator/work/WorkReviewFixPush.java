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
        if (!WorkReviewFixLifecycle.inProgress(facts)) return false;
        WorkItemEvent item = facts.getLast();
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        WorkExecution pushed = item.progress().execution();
        WorkExecution base = request.progress().execution();
        if (!"review".equals(item.phase()) || !item.workItemId().equals(request.workItemId())
                || pushed == null || pushed.pullRequest() == null
                || base == null || base.pullRequest() == null || base.pullRequest().number() != pushed.pullRequest().number()
                || pushed.head().equals(base.head())) return false;
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET state='ci_failed', fixed_head=?, still_open=NULL, updated_at=now()
                 WHERE fix_id=? AND work_item_id=? AND generation=? AND review_id=? AND pr_number=?
                   AND reviewed_head=? AND state='fixing'
                """)) {
            ps.setString(1, pushed.head());
            ps.setObject(2, request.progress().attemptId());
            ps.setString(3, item.workItemId());
            ps.setLong(4, item.generation());
            ps.setString(5, reviewId);
            ps.setLong(6, pushed.pullRequest().number());
            ps.setString(7, base.head());
            return ps.executeUpdate() == 1;
        }
    }
}
