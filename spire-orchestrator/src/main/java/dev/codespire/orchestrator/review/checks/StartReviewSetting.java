package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.orchestrator.repository.StartReview;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * A repository's "Start review" (V121), read when a review would start, and which checks it waits for (V151), read
 * on every read of a waiting head's checks. Its own reader rather than one more method on
 * {@code RepositoryRegistry}, which is at its size limit.
 */
@ApplicationScoped
public class StartReviewSetting {

    @Inject
    DataSource dataSource;

    /** The repository's setting; {@link StartReview#DEFAULT} when the row is missing, so nothing waits on a guess. */
    public StartReview of(UUID repositoryId) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT start_review FROM repository WHERE id = ?")) {
            statement.setObject(1, repositoryId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? StartReview.valueOf(rows.getString(1)) : StartReview.DEFAULT;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Start review setting read failed for repository " + repositoryId, failure);
        }
    }

    /**
     * The checks the repository's reviews wait for; {@code REQUIRED}, what every repository did before V151, when the
     * row is missing. Read on every read of the checks, so the first read, the next ones and a skipped head read again
     * all count the same set, the one chosen now.
     */
    public CheckScope checkScope(UUID repositoryId) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT checks_scope FROM repository WHERE id = ?")) {
            statement.setObject(1, repositoryId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? CheckScope.valueOf(rows.getString(1)) : CheckScope.REQUIRED;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Checks setting read failed for repository " + repositoryId, failure);
        }
    }

    /**
     * The condition a {@code review_checks_wait} claim adds so a read made in one setting is not claimed after a save
     * of another: it is checked in the claim's own statement (review of PR artyomsv/code-spire#630). Bound by
     * {@link #bindStillAsked}; a missing row counts as {@code REQUIRED}, as {@link #checkScope} reads it. A check
     * repair's decision adds it for the same reason.
     */
    public static final String STILL_ASKED = " AND COALESCE((SELECT r.checks_scope FROM repository r"
            + " WHERE r.id = review_checks_wait.repository_id), ?) = ?";

    public static void bindStillAsked(PreparedStatement statement, int first, CheckScope asked) throws SQLException {
        statement.setString(first, CheckScope.REQUIRED.name());
        statement.setString(first + 1, asked.name());
    }
}
