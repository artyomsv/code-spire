package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand.LabelChecksFailed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Clears the review worker's claims for one head before that head is reviewed again by a revival, so the worker runs
 * the model instead of replaying a result an earlier round on the same commit stored. Narrower than a dashboard
 * Re-run's clear: only claims whose slot is the revived commit go. A conversation's receipts (replies, filed findings,
 * notices) are slotted by thread, never by commit, so a redelivered reply is still answered once; the run's
 * {@code review: ci-failed} receipt stays as well. The round after Continue on a work item uses {@link #clearBefore}.
 */
@ApplicationScoped
public class RevivedHeadClaims {

    private static final String TABLE = "worker.comment_idempotency";
    private static final String NOT_SENT = " AND NOT EXISTS (SELECT 1 FROM review_status s WHERE s.review_id = ?"
            + " AND COALESCE(s.run_round, 0) >= ? AND NOT EXISTS (SELECT 1 FROM review_checks_wait w"
            + " WHERE w.review_id = s.review_id AND w.round = ? AND w.state IN ('admitted', 'waiting')))";

    @Inject
    DataSource dataSource;

    /** Before the round is admitted: only for a caller whose admission no other round of this head can win. */
    public void clear(String reviewId, String head) {
        clearBefore(reviewId, head, Integer.MAX_VALUE);
    }

    /**
     * After {@code round} was admitted and before its first command, under the review's round lock. A second call, after
     * a crash, clears nothing once that command can have been sent: the claims are then the round's own. The header names
     * the round before the command goes out, and a round that still waits for its checks has sent none.
     */
    public void clearBefore(String reviewId, String head, int round) {
        try (Connection connection = dataSource.getConnection()) {
            if (!exists(connection)) return;
            try (PreparedStatement statement = connection.prepareStatement("DELETE FROM " + TABLE
                    + " WHERE review_id = ? AND commit = ? AND NOT starts_with(anchor_key, ?)" + NOT_SENT)) {
                statement.setString(1, reviewId);
                statement.setString(2, head);
                statement.setString(3, LabelChecksFailed.RECEIPT_PREFIX);
                statement.setString(4, reviewId);
                statement.setInt(5, round);
                statement.setInt(6, round);
                statement.executeUpdate();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("The worker claims of review " + reviewId + " on " + head
                    + " could not be cleared; the sweep tries again", failure);
        }
    }

    /** A deployment whose worker never ran here has no table, and nothing to clear. */
    private static boolean exists(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            statement.setString(1, TABLE);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getBoolean(1);
            }
        }
    }
}
