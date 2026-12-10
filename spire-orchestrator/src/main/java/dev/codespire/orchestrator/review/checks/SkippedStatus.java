package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Projects a skip for failed checks as {@code skipped}, only over the header of the run it ended. A skipped run may be
 * revived (ADR-047 amended 2026-12-10), so the projector can deliver the skip after the revived round wrote its own
 * header ("Waiting for checks" or "reviewing"); writing by review id alone would hide that live round, and Archive
 * would then accept it. The skipped run's round is the count of {@code ReviewRequested} stored before the skip's
 * event, read in the same statement as the write.
 */
@ApplicationScoped
public class SkippedStatus {

    @Inject
    DataSource dataSource;

    @Inject
    ReviewProjection projection;

    /** The skip stored at {@code sequence} in the review's stream; nothing when a later round holds the header. */
    public void project(String reviewId, long sequence) {
        if (write(reviewId, sequence) == 1) projection.touch(reviewId);
    }

    private int write(String reviewId, long sequence) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "UPDATE review_status SET status = ?, updated_at = now() WHERE review_id = ?"
                        + " AND COALESCE(run_round, 0) <= (SELECT count(*) FROM event_log WHERE stream_id = ?"
                        + " AND event_type = ? AND sequence < ?)")) {
            statement.setString(1, ChecksWaitStatus.SKIPPED);
            statement.setString(2, reviewId);
            statement.setString(3, reviewId);
            statement.setString(4, ReviewRuns.REQUEST_EVENT);
            statement.setLong(5, sequence);
            return statement.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("The skipped status of review " + reviewId + " could not be written;"
                    + " the event is redelivered", failure);
        }
    }
}
