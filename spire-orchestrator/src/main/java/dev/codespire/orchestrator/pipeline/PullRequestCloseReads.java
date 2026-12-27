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

/** What a close that no webhook reported needs from the review rows (artyomsv/code-spire#777). Only reads. */
@ApplicationScoped
public class PullRequestCloseReads {

    /** The history line the saga writes for every report of an open pull request, before it writes the state OPEN. */
    static final String REPORT = "PullRequestEventReceived";

    private static final String OPEN_REVIEWS = """
            SELECT repository_id, review_id, workspace, slug, pr_id FROM review_status
             WHERE pr_state = 'OPEN' AND archived_at IS NULL AND repository_id IS NOT NULL
             ORDER BY repository_id, review_id
            """;

    private static final String FIND = """
            SELECT s.pr_state, s.archived_at IS NOT NULL AS archived,
                   (SELECT COALESCE(MAX(e.seq), 0) FROM review_event e
                     WHERE e.review_id = s.review_id AND e.type = ?) AS last_report
              FROM review_status s WHERE s.review_id = ?
            """;

    @Inject
    DataSource dataSource;

    /** A review stored with an open pull request. */
    record OpenReview(UUID repositoryId, String reviewId, RepoRef repo, long prId) {
    }

    /** A review's row: its pull request's stored state, and the place of the last report in its history (0 for none). */
    record Row(String prState, boolean archived, long lastReport) {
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
            statement.setString(2, reviewId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new Row(rows.getString("pr_state"), rows.getBoolean("archived"),
                        rows.getLong("last_report"))) : Optional.empty();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("The pull request state of " + reviewId + " could not be read", failure);
        }
    }
}
