package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * Whether a review fix builds on the model the repository reviews with (AUTONOMY.md: the review model must differ from
 * the build model; artyomsv/code-spire#623). Only a warning: the operator's profile decides, and an unknown review model
 * is not the same one.
 */
@ApplicationScoped
public class WorkReviewFixModel {
    private static final org.jboss.logging.Logger LOG = org.jboss.logging.Logger.getLogger(WorkReviewFixModel.class);

    @Inject DataSource dataSource;
    @Inject dev.codespire.orchestrator.llm.LlmDefaultModel defaultModel;

    boolean sameModel(WorkItemEvent item) {
        String build = item.preparation() == null ? null : item.preparation().model();
        if (build == null) return false;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT review_harness,review_harness_model,review_llm_model FROM repository WHERE id=?")) {
            ps.setObject(1, item.repositoryId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                String review = rs.getString(1) != null ? rs.getString(2) : rs.getString(3);
                if (review == null && rs.getString(1) == null) review = defaultModel.view().model();
                return build.equals(review);
            }
        } catch (SQLException | RuntimeException unreadable) {
            LOG.warnf("work item %s: the review model could not be read (%s); the review fix is not marked as sharing it",
                    item.workItemId(), unreadable.getClass().getSimpleName());
            return false;
        }
    }
}
