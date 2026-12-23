package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;

/** Records the outcome of the previous push before the next request or hand-off ends its span. */
final class WorkReviewFixPush {
    private WorkReviewFixPush() {}

    /** How a pushed round ended. @param stillOpen how many targets are left, or null when nothing established it */
    record Outcome(String reviewId, String state, Integer stillOpen) {
        /** CI failed on the push, so the review was skipped and counted nothing. */
        static Outcome ciFailed(String reviewId) { return new Outcome(reviewId, "ci_failed", null); }

        /** The base moved and the push conflicts with it, so its checks never start and no review looks at it. */
        static Outcome conflicted(String reviewId) { return new Outcome(reviewId, "conflicted", null); }

        static Outcome reviewed(String reviewId, Integer stillOpen) { return new Outcome(reviewId, "done", stillOpen); }
    }

    /** Caller holds the item and review locks and has validated the skip against the latest delivered head. */
    static boolean ciFailed(Connection c, List<WorkItemEvent> facts, String reviewId) throws SQLException {
        return finish(c, facts, Outcome.ciFailed(reviewId));
    }

    /** As {@link #ciFailed}, for a push whose review still waits because the pull request conflicts again. */
    static boolean conflicted(Connection c, List<WorkItemEvent> facts, String reviewId) throws SQLException {
        return finish(c, facts, Outcome.conflicted(reviewId));
    }

    /** Ends the round the item's latest request started, once its own push is what the item holds. */
    static boolean finish(Connection c, List<WorkItemEvent> facts, Outcome outcome) throws SQLException {
        if (!WorkReviewFixLifecycle.inProgress(facts) || !holdsItsPush(facts)) return false;
        WorkItemEvent item = facts.getLast();
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        WorkExecution pushed = item.progress().execution();
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET state=?, fixed_head=?, still_open=?, updated_at=now()
                 WHERE fix_id=? AND work_item_id=? AND generation=? AND review_id=? AND pr_number=?
                   AND reviewed_head=? AND state='fixing'
                """)) {
            ps.setString(1, outcome.state());
            ps.setString(2, pushed.head());
            ps.setObject(3, outcome.stillOpen(), Types.INTEGER);
            ps.setObject(4, request.progress().attemptId());
            ps.setString(5, item.workItemId());
            ps.setLong(6, item.generation());
            ps.setString(7, outcome.reviewId());
            ps.setLong(8, pushed.pullRequest().number());
            ps.setString(9, request.progress().execution().head());
            return ps.executeUpdate() == 1;
        }
    }

    /** The item is at review on a new head of the same pull request, and the request's own delivery put it there. */
    private static boolean holdsItsPush(List<WorkItemEvent> facts) {
        WorkItemEvent item = facts.getLast();
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        WorkExecution pushed = item.progress().execution();
        WorkExecution base = request.progress().execution();
        if (!"review".equals(item.phase()) || !item.workItemId().equals(request.workItemId())
                || pushed == null || pushed.pullRequest() == null
                || base == null || base.pullRequest() == null || base.pullRequest().number() != pushed.pullRequest().number()
                || pushed.head().equals(base.head())) return false;
        return facts.reversed().stream().takeWhile(event -> event != request)
                .filter(event -> event.generation() == item.generation() && "deliver".equals(event.phase())
                        && "PHASE_COMPLETED".equals(event.milestone())).findFirst()
                .filter(delivery -> pushed.equals(delivery.progress().execution())).isPresent();
    }
}
