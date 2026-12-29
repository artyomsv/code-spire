package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.readmodel.ReviewProjection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * The review header of a round no person asked for, a revived skip's or a restarted failure's: in progress, a fresh run
 * token, its round, why it runs, and the head it was accepted
 * on, in one statement fenced to an earlier round (V121). The head is written too because the header may name another
 * commit: a redelivered event of an earlier head refreshes the header although the aggregate declines it, and the
 * readying of this round ({@link ChecksWaitStore#ready}) and an immediate start never write it again. Without it the
 * run fetches the old head, and the commit-guarded verdict and baseline writes for the revived head match no row.
 *
 * <p>The attempt goes back to 1: the round gets the quick retries of ADR-016 in full. A restarted review had used them
 * up, so its first transient fault would otherwise be its last.
 */
@ApplicationScoped
public class RevivalHeader {

    /** SQL for a fresh, opaque run token, as a dashboard Re-run writes one. */
    private static final String NEW_RUN_TOKEN = "md5(random()::text || clock_timestamp()::text)";

    @Inject
    DataSource dataSource;

    @Inject
    ReviewProjection projection;

    /** The accepted round and the head it reviews. */
    public record Round(String reviewId, String head, int number) {
    }

    /** Writes the round's header once, with why it runs; nothing over a header this or a later round wrote. */
    public void start(Round round, String note) {
        if (write(round, note) == 1) projection.touch(round.reviewId());
    }

    private int write(Round round, String note) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "UPDATE review_status SET status = 'reviewing', stage = ?, attempt = 1, error_detail = NULL, retry_at = NULL,"
                        + " note = ?, commit_sha = ?,"
                        + " run_token = " + NEW_RUN_TOKEN + ", run_round = ?, updated_at = now()"
                        + " WHERE review_id = ? AND COALESCE(run_round, 0) < ?")) {
            statement.setInt(1, ReviewProjection.STAGE_DIFF);
            statement.setString(2, note);
            statement.setString(3, round.head());
            statement.setInt(4, round.number());
            statement.setString(5, round.reviewId());
            statement.setInt(6, round.number());
            return statement.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("The header of review " + round.reviewId() + " round " + round.number()
                    + " could not be written; the sweep resumes it", failure);
        }
    }
}
