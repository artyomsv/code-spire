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
 * {@code review: ci-failed} receipt stays as well.
 */
@ApplicationScoped
public class RevivedHeadClaims {

    private static final String TABLE = "worker.comment_idempotency";

    @Inject
    DataSource dataSource;

    public void clear(String reviewId, String head) {
        try (Connection connection = dataSource.getConnection()) {
            if (!exists(connection)) return;
            try (PreparedStatement statement = connection.prepareStatement("DELETE FROM " + TABLE
                    + " WHERE review_id = ? AND commit = ? AND NOT starts_with(anchor_key, ?)")) {
                statement.setString(1, reviewId);
                statement.setString(2, head);
                statement.setString(3, LabelChecksFailed.RECEIPT_PREFIX);
                statement.executeUpdate();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("The worker claims of review " + reviewId + " on " + head
                    + " could not be cleared; the revival is retried by the sweep", failure);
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
