package dev.codespire.orchestrator.readmodel;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The end of a pull request that a forge read found, as one write: its state, the end of the "answering" mark and the
 * history line commit together or not at all (artyomsv/code-spire#777). So a fault leaves the review open, and the next
 * hourly check does all of it again.
 *
 * @param state      {@code MERGED} or {@code CLOSED}
 * @param lastReport the place of the last {@link #REPORT} in the history before the forge was asked (0 for none)
 * @param detail     the history line's text
 */
public record PullRequestEnd(String reviewId, String state, long lastReport, String detail) {

    /** The history line the saga writes for every report of an open pull request, before it writes the state OPEN. */
    public static final String REPORT = "PullRequestEventReceived";

    private static final String OPEN = "OPEN";
    private static final String LOCK = """
            SELECT pr_state, archived_at IS NOT NULL AS archived FROM review_status WHERE review_id = ? FOR UPDATE
            """;
    private static final String LAST_REPORT = """
            SELECT COALESCE(MAX(seq), 0) FROM review_event WHERE review_id = ? AND type = ?
            """;
    private static final String WRITE = """
            UPDATE review_status SET pr_state = ?, answering = false, updated_at = now() WHERE review_id = ?
            """;

    public enum Outcome {
        /** This write ended it. */
        ENDED,
        /** It had ended before; nothing was written. */
        ENDED_BEFORE,
        /** Archived, gone, or reported again since the forge was asked; nothing was written. */
        MOVED_ON
    }

    /**
     * Decided and written under the row's lock. The last report is read in its own statement after the lock: the saga
     * writes its line before its OPEN, so either the line is seen here, or that OPEN waits for this lock and stands. A
     * subquery of the locking statement would still see the history as it was before the wait.
     */
    Outcome write(Connection c) throws SQLException {
        try (PreparedStatement lock = c.prepareStatement(LOCK)) {
            lock.setString(1, reviewId);
            try (ResultSet row = lock.executeQuery()) {
                if (!row.next() || row.getBoolean("archived")) return Outcome.MOVED_ON;
                if (!OPEN.equals(row.getString("pr_state"))) return Outcome.ENDED_BEFORE;
            }
        }
        if (lastReportNow(c) != lastReport) return Outcome.MOVED_ON;
        try (PreparedStatement write = c.prepareStatement(WRITE)) {
            write.setString(1, state);
            write.setString(2, reviewId);
            write.executeUpdate();
        }
        EventLines.insertInTransaction(c,
                new EventLine(reviewId, "integration", "PullRequestClosed", detail, null, null));
        return Outcome.ENDED;
    }

    private long lastReportNow(Connection c) throws SQLException {
        try (PreparedStatement last = c.prepareStatement(LAST_REPORT)) {
            last.setString(1, reviewId);
            last.setString(2, REPORT);
            try (ResultSet row = last.executeQuery()) {
                row.next();
                return row.getLong(1);
            }
        }
    }
}
