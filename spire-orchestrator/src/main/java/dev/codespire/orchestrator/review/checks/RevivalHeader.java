package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.readmodel.ReviewProjection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * A revived round's review header: in progress, a fresh run token, its round, why it runs, and the head it was accepted
 * on, in one statement fenced to an earlier round (V121). The head is written too because the header may name another
 * commit: a redelivered event of an earlier head refreshes the header although the aggregate declines it, and the
 * readying of this round ({@link ChecksWaitStore#ready}) and an immediate start never write it again. Without it the
 * run fetches the old head, and the commit-guarded verdict and baseline writes for the revived head match no row.
 */
@ApplicationScoped
public class RevivalHeader {

    /** SQL for a fresh, opaque run token, as a dashboard Re-run writes one. */
    private static final String NEW_RUN_TOKEN = "md5(random()::text || clock_timestamp()::text)";

    @Inject
    DataSource dataSource;

    @Inject
    ReviewProjection projection;

    /** Writes the header of {@code round} on {@code head} once; nothing over a header this or a later round wrote. */
    public void start(String reviewId, String head, int round) {
        if (write(reviewId, head, round) == 1) projection.touch(reviewId);
    }

    private int write(String reviewId, String head, int round) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "UPDATE review_status SET status = 'reviewing', stage = ?, error_detail = NULL, note = ?, commit_sha = COALESCE(commit_sha, ?),"
                        + " run_token = " + NEW_RUN_TOKEN + ", run_round = ?, updated_at = now()"
                        + " WHERE review_id = ? AND COALESCE(run_round, 0) < ?")) {
            statement.setInt(1, ReviewProjection.STAGE_DIFF);
            statement.setString(2, SkippedRunRevival.NOTE);
            statement.setString(3, head);
            statement.setInt(4, round);
            statement.setString(5, reviewId);
            statement.setInt(6, round);
            return statement.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("The header of review " + reviewId + " round " + round + " could not be"
                    + " written; the sweep resumes the revival", failure);
        }
    }
}
