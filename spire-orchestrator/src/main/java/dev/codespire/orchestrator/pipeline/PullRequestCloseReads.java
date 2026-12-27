package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.scm.RepoRef;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What the end of a pull request needs from the review rows (artyomsv/code-spire#777). Only reads. */
@ApplicationScoped
public class PullRequestCloseReads {

    /** The history line the saga writes for every report of an open pull request. */
    static final String REPORT = "PullRequestEventReceived";
    /** The history line of a close, and the last thing a close writes. */
    static final String CLOSE = "PullRequestClosed";

    private static final String OPEN_REVIEWS = """
            SELECT repository_id, review_id, workspace, slug, pr_id FROM review_status
             WHERE pr_state = 'OPEN' AND archived_at IS NULL AND repository_id IS NOT NULL
             ORDER BY repository_id, review_id
            """;

    private static final String FIND = """
            SELECT s.pr_state, s.status,
                   (SELECT COALESCE(MAX(e.seq), 0) FROM review_event e
                     WHERE e.review_id = s.review_id AND e.type = ?) AS last_report,
                   (SELECT COALESCE(MAX(e.seq), 0) FROM review_event e
                     WHERE e.review_id = s.review_id AND e.type = ?) AS last_close
              FROM review_status s WHERE s.review_id = ?
            """;

    @Inject
    DataSource dataSource;

    /** A review stored with an open pull request. */
    record OpenReview(UUID repositoryId, String reviewId, RepoRef repo, long prId) {
    }

    /**
     * A review's row.
     *
     * @param lastReport the place of the last {@link #REPORT} in its history (0 for none)
     * @param lastClose  the place of the last {@link #CLOSE} in its history (0 for none)
     */
    record Row(String prState, String status, long lastReport, long lastClose) {

        /** Whether a close to {@code state} was done to its end, and the pull request was not reported since. */
        boolean endedAs(String state) {
            return state.equals(prState) && lastClose > lastReport;
        }

        boolean showsCancelled() {
            return "cancelled".equals(status);
        }
    }

    /** Every review whose pull request is stored as open, without the archived ones and those with no repository. */
    List<OpenReview> openReviews() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(OPEN_REVIEWS);
             ResultSet rows = statement.executeQuery()) {
            List<OpenReview> reviews = new ArrayList<>();
            while (rows.next()) {
                reviews.add(new OpenReview(rows.getObject("repository_id", UUID.class), rows.getString("review_id"),
                        new RepoRef(rows.getString("workspace"), rows.getString("slug")), rows.getLong("pr_id")));
            }
            return reviews;
        } catch (SQLException failure) {
            throw new IllegalStateException("The open reviews could not be read", failure);
        }
    }

    Optional<Row> find(String reviewId) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(FIND)) {
            statement.setString(1, REPORT);
            statement.setString(2, CLOSE);
            statement.setString(3, reviewId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new Row(rows.getString("pr_state"), rows.getString("status"),
                        rows.getLong("last_report"), rows.getLong("last_close"))) : Optional.empty();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("The end of the pull request of " + reviewId + " could not be read", failure);
        }
    }
}
