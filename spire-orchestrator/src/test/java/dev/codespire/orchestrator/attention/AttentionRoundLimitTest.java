package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.readmodel.ReviewRoundState;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The round limit's attention row (round-aware re-review slice 4, V138): raised once per open pull request the limit
 * holds, cleared by a reset, gone once the pull request is merged or closed.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class AttentionRoundLimitTest {

    private static final String CODE = RoundLimitAttentionRows.CODE;

    @Inject AttentionQueries queries;
    @Inject DataSource dataSource;
    @Inject ReviewRoundState roundState;

    private final String workspace = "TEST-" + UUID.randomUUID();

    @AfterEach
    void removeReviews() {
        sql("DELETE FROM review_status WHERE workspace = ?", workspace);
    }

    @Test
    void aHeldOpenPullRequestIsListedOnce() {
        String reviewId = review(1, "OPEN");
        roundState.markRoundLimit(reviewId, "TEST-head-1");
        roundState.markRoundLimit(reviewId, "TEST-head-2");

        List<AttentionView> rows = rows(1);
        assertEquals(1, rows.size());
        assertEquals(AttentionView.Severity.WARNING, rows.getFirst().severity());
        assertTrue(rows.getFirst().message().contains("reached the round limit"), rows.getFirst().message());
    }

    /** Review Focus 4: a reset clears the row, and a later hold raises it again. */
    @Test
    void aResetClearsTheRowAndALaterHoldRaisesItAgain() {
        String reviewId = review(2, "OPEN");
        roundState.markRoundLimit(reviewId, "TEST-head-1");

        roundState.resetRounds(reviewId, null);
        assertTrue(rows(2).isEmpty());

        roundState.markRoundLimit(reviewId, "TEST-head-2");
        assertEquals(1, rows(2).size());
    }

    @Test
    void aMergedPullRequestIsNotListed() {
        String reviewId = review(3, "MERGED");
        roundState.markRoundLimit(reviewId, "TEST-head-1");

        assertTrue(rows(3).isEmpty());
    }

    @Test
    void aPullRequestTheLimitNeverHeldIsNotListed() {
        review(4, "OPEN");

        assertTrue(rows(4).isEmpty());
    }

    private List<AttentionView> rows(long pr) {
        String subject = workspace + "/TEST-REPO#" + pr;
        return queries.collect().stream().filter(v -> CODE.equals(v.code()) && subject.equals(v.subject())).toList();
    }

    private String review(long pr, String prState) {
        String reviewId = "github:" + workspace + "/TEST-REPO#" + pr;
        sql("INSERT INTO review_status (review_id, workspace, slug, pr_id, status, pr_state, created_at, updated_at)"
                + " VALUES (?, ?, 'TEST-REPO', ?, 'completed', ?, now(), now())", reviewId, workspace, pr, prState);
        return reviewId;
    }

    private void sql(String statement, Object... parameters) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(statement)) {
            for (int i = 0; i < parameters.length; i++) s.setObject(i + 1, parameters[i]);
            s.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
