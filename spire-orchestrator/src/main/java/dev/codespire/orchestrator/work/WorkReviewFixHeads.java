package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitStop;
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

    /**
     * Frees this head after a hand-off that must not use it up. One for a limit, which the operator may have raised, made
     * no run and is removed. One of a base merge whose run failed or was refused (artyomsv/code-spire#694) pushed nothing,
     * but it has a run and a reason: it is superseded (V162), and the item keeps showing it beside the new round. So is
     * one whose fix stopped at a limit (artyomsv/code-spire#755); a fix that a person cancelled has no such note and stays.
     */
    static void release(Connection c, WorkItemEvent item, String head) throws SQLException {
        update(c, """
                DELETE FROM work_review_fix WHERE work_item_id=? AND generation=? AND reviewed_head=? AND state='handed'
                   AND reason IN ('review_fix_item_limit_reached','review_fix_conflict_limit_reached')""", item, head);
        update(c, """
                UPDATE work_review_fix SET superseded=true,updated_at=now()
                 WHERE work_item_id=? AND generation=? AND reviewed_head=? AND state='handed' AND NOT superseded AND base_tip IS NOT NULL
                   AND reason IN ('review_fix_conflict_run_failed','review_fix_merge_missing','review_fix_protected_paths')""", item, head);
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET superseded=true,updated_at=now()
                 WHERE work_item_id=? AND generation=? AND reviewed_head=? AND state='handed' AND NOT superseded
                   AND reason='review_fix_stopped' AND note = ANY(?)""")) {
            bind(ps, item, head);
            ps.setArray(4, c.createArrayOf("text", WorkLimitStop.FIX_STOPS.toArray()));
            ps.executeUpdate();
        }
    }

    private static void update(Connection c, String sql, WorkItemEvent item, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, item, head);
            ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, WorkItemEvent item, String head) throws SQLException {
        ps.setString(1, item.workItemId());
        ps.setLong(2, item.generation());
        ps.setString(3, head);
    }
}
