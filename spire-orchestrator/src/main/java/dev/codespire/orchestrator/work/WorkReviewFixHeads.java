package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Whether a reviewed head already had its one batch. A head is fixed at most once per generation, except where a person's
 * Recheck may ask again. Caller holds the item lock, and the item's limits still count every run, so nothing repeats by
 * itself.
 */
final class WorkReviewFixHeads {
    private WorkReviewFixHeads() {}

    /** A batch counts for its head until a Recheck supersedes it. */
    static boolean made(Connection c, WorkItemEvent item, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM work_review_fix WHERE work_item_id=? AND generation=? AND reviewed_head=? AND NOT superseded")) {
            bind(ps, item, head);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static void bind(PreparedStatement ps, WorkItemEvent item, String head) throws SQLException {
        ps.setString(1, item.workItemId());
        ps.setLong(2, item.generation());
        ps.setString(3, head);
    }
}
