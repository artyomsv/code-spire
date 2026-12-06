package dev.codespire.orchestrator.review.agents;

import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * A repository's "Review depth" and "When an agent fails" (V130), read when a review is generated and when its agents
 * fan out. Its own reader rather than one more method on {@code RepositoryRegistry}, which is at its size limit.
 */
@ApplicationScoped
public class ReviewAgentSettings {

    /** How a repository's agents run and what a review does when one of them does not finish. */
    public record Shape(ReviewDepth depth, AgentFailurePolicy onFailure) {

        /** What a repository from before the settings, or a missing one, reviews under. */
        public static final Shape DEFAULT = new Shape(ReviewDepth.DEFAULT, AgentFailurePolicy.DEFAULT);
    }

    @Inject
    DataSource dataSource;

    /** The repository's settings; {@link Shape#DEFAULT} when the row is missing, so nothing fans out on a guess. */
    public Shape of(UUID repositoryId) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT review_depth, agent_failure FROM repository WHERE id = ?")) {
            statement.setObject(1, repositoryId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new Shape(ReviewDepth.valueOf(rows.getString(1)),
                        AgentFailurePolicy.valueOf(rows.getString(2))) : Shape.DEFAULT;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Review agent settings read failed for repository " + repositoryId, failure);
        }
    }
}
