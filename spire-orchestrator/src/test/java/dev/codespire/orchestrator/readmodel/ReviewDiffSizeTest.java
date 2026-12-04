package dev.codespire.orchestrator.readmodel;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The diff size a harness launch scales its run with is kept per commit (review quality increment 6c, V127). */
@QuarkusTest
class ReviewDiffSizeTest {

    @Inject ReviewProjection projection;
    @Inject DataSource dataSource;

    private final String workspace = "TEST-" + UUID.randomUUID();
    private final String reviewId = "github:" + workspace + "/TEST-REPO#1";

    @AfterEach
    void removeReview() {
        sql("DELETE FROM review_status WHERE workspace = ?", workspace);
    }

    @Test
    void theSizeIsReadForItsOwnCommitOnly() {
        sql("INSERT INTO review_status (review_id, workspace, slug, pr_id, status, pr_state, created_at, updated_at)"
                + " VALUES (?, ?, 'TEST-REPO', 1, 'reviewing', 'OPEN', now(), now())", reviewId, workspace);
        assertEquals(Optional.empty(), projection.diffSizeOf(reviewId, "TEST-head-1"), "nothing measured yet");

        projection.setDiffSize(reviewId, "TEST-head-1", 204_800, false);

        assertEquals(Optional.of(new ReviewProjection.DiffSize(204_800, false)),
                projection.diffSizeOf(reviewId, "TEST-head-1"));
        assertEquals(Optional.empty(), projection.diffSizeOf(reviewId, "TEST-head-2"),
                "a size measured at another head is never used");

        projection.setDiffSize(reviewId, "TEST-head-2", 10, true);

        assertEquals(Optional.of(new ReviewProjection.DiffSize(10, true)), projection.diffSizeOf(reviewId, "TEST-head-2"));
        assertEquals(Optional.empty(), projection.diffSizeOf(reviewId, "TEST-head-1"));
    }

    private void sql(String statement, Object... parameters) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(statement)) {
            for (int i = 0; i < parameters.length; i++) {
                s.setObject(i + 1, parameters[i]);
            }
            s.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
