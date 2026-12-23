package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/** A review fix whose run failed or committed nothing: its batch and its item go to the operator, for one reason. */
final class WorkReviewFixFailure {
    private WorkReviewFixFailure() {}

    /**
     * Marks the batch handed over, in the caller's transaction.
     *
     * @param charged the item with the failed run's use counted
     * @return the item at review on the execution the review held, for the caller to append
     */
    static WorkItemEvent handed(Connection c, WorkItemEvent requested, WorkItemEvent charged) throws SQLException {
        UUID fixId = requested.progress().attemptId();
        String reason = mergesTheBase(c, fixId) ? "review_fix_conflict_run_failed" : "review_fix_run_failed";
        WorkReviewFixRows.handed(c, fixId, reason, null);
        return WorkReviewFixLifecycle.handed(charged, reason, requested.progress().execution());
    }

    private static boolean mergesTheBase(Connection c, UUID fixId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_review_fix WHERE fix_id=? AND base_tip IS NOT NULL")) {
            ps.setObject(1, fixId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
