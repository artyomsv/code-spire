package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.command.ActionCommand.LabelChecksFailed;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.scm.RepoRef;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A Re-run clears every model call's claim of the review, the separate agents' too (review agents 2b, Decision 5): the
 * new run's agents then pay for their own answers instead of re-emitting the earlier run's.
 */
@QuarkusTest
class ReviewProjectionAgentClaimsIT {

    private static final RepoRef REPO = new RepoRef("TEST-agents", "TEST-web");
    private static final String COMMIT = "sha-agents";

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    @Test
    void rerunClearsEveryAgentClaim() throws SQLException {
        String id = ReviewIds.reviewId(REPO, 4190L);
        String receipt = LabelChecksFailed.RECEIPT_PREFIX + 1;
        createWorkerTable();
        for (String claim : List.of("LLM", "LLM:combined#1", "LLM:agent:security#1", "LLM:agent:migrations#1", receipt)) {
            insertClaim(id, claim);
        }

        projection.clearWorkerIdempotency(id);

        assertEquals(List.of(receipt), anchorsOf(id), "only the ci-failed receipt survives the re-run");
    }

    /** The same shape ReviewProjectionTest creates, so any of these tests may create it first. */
    private void createWorkerTable() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS worker");
            st.execute("CREATE TABLE IF NOT EXISTS worker.comment_idempotency ("
                    + "review_id text NOT NULL, commit text NOT NULL, anchor_key text NOT NULL, "
                    + "comment_id text, posted_at timestamptz, created_at timestamptz DEFAULT now(), "
                    + "PRIMARY KEY (review_id, commit, anchor_key))");
        }
    }

    private void insertClaim(String reviewId, String anchorKey) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO worker.comment_idempotency (review_id, commit, anchor_key) VALUES (?, ?, ?)")) {
            ps.setString(1, reviewId);
            ps.setString(2, COMMIT);
            ps.setString(3, anchorKey);
            ps.executeUpdate();
        }
    }

    private List<String> anchorsOf(String reviewId) throws SQLException {
        List<String> anchors = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT anchor_key FROM worker.comment_idempotency WHERE review_id = ? ORDER BY anchor_key")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    anchors.add(rs.getString(1));
                }
            }
        }
        return anchors;
    }
}
