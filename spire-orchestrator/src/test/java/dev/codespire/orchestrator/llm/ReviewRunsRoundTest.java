package dev.codespire.orchestrator.llm;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.OptionalInt;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The posted reviews of a pull request, counted from its stream (round-aware re-review, spec §1): every
 * {@code ReviewCompleted}, rows written before the feature included, and nothing else.
 */
@QuarkusTest
class ReviewRunsRoundTest {

    @Inject
    ReviewRuns runs;

    @Inject
    DataSource dataSource;

    @Test
    void aReviewWithNothingPostedHasZero() {
        assertEquals(OptionalInt.of(0), runs.postedReviews(review()));
    }

    /** Review Focus 1: a pull request already past round 3 when this deploys counts the rows already in its stream. */
    @Test
    void everyPostedReviewCountsAndRequestsDoNot() {
        String review = review();
        for (int i = 1; i <= 4; i++) {
            append(review, 2L * i - 1, "ReviewRequested");
            append(review, 2L * i, "ReviewCompleted");
        }
        append(review, 9, "ReviewRequested");

        assertEquals(OptionalInt.of(4), runs.postedReviews(review));
    }

    @Inject
    dev.codespire.orchestrator.readmodel.ReviewProjection projection;

    @Inject
    dev.codespire.orchestrator.readmodel.ReviewRoundState roundState;

    /** Slice 4: a reset starts the count again; only the reviews posted after it count, and never below 0. */
    @Test
    void aResetCountsOnlyTheReviewsPostedAfterIt() {
        String review = review();
        projection.registerHeader(review, new dev.codespire.contract.scm.RepoRef("TEST-POSTED", "TEST-REPO"), 1L,
                "t", "a", "aid", "src", "dst", "c1", "http://x", "github", "reviewing", 0);
        for (int i = 1; i <= 5; i++) {
            append(review, i, "ReviewCompleted");
        }
        roundState.resetRounds(review, "TEST-main");
        assertEquals(OptionalInt.of(0), runs.postedReviews(review));

        append(review, 6, "ReviewCompleted");
        assertEquals(OptionalInt.of(1), runs.postedReviews(review));
        assertEquals(java.util.Optional.of("TEST-main"), roundState.targetBranchOf(review));
    }

    /** Slice 4: the first admitted run records the target branch; a later record never replaces it, a reset does. */
    @Test
    void theTargetBranchIsRecordedOnceAndMovedOnlyByAReset() {
        String review = review();
        projection.registerHeader(review, new dev.codespire.contract.scm.RepoRef("TEST-POSTED", "TEST-REPO"), 1L,
                "t", "a", "aid", "src", "dst", "c1", "http://x", "github", "reviewing", 0);

        roundState.recordTargetBranch(review, "TEST-main");
        roundState.recordTargetBranch(review, "TEST-other");
        assertEquals(java.util.Optional.of("TEST-main"), roundState.targetBranchOf(review));

        roundState.resetRounds(review, "TEST-other");
        assertEquals(java.util.Optional.of("TEST-other"), roundState.targetBranchOf(review));
    }

    /** Slice 4: the round limit's hold is set once and cleared by a reset. */
    @Test
    void aResetClearsTheRoundLimitHold() {
        String review = review();
        projection.registerHeader(review, new dev.codespire.contract.scm.RepoRef("TEST-POSTED", "TEST-REPO"), 1L,
                "t", "a", "aid", "src", "dst", "c1", "http://x", "github", "reviewing", 0);
        org.junit.jupiter.api.Assertions.assertFalse(roundState.roundLimitRaised(review));

        roundState.markRoundLimit(review, "TEST-head-1");
        org.junit.jupiter.api.Assertions.assertTrue(roundState.roundLimitRaised(review));
        assertEquals(java.util.Optional.of("TEST-head-1"), roundState.roundLimitHead(review));

        roundState.resetRounds(review, null);
        org.junit.jupiter.api.Assertions.assertFalse(roundState.roundLimitRaised(review));
        assertEquals(java.util.Optional.empty(), roundState.roundLimitHead(review));

        // A round below the limit releases a hold the same way (review of PR artyomsv/code-spire#539).
        roundState.markRoundLimit(review, "TEST-head-2");
        roundState.clearRoundLimit(review);
        org.junit.jupiter.api.Assertions.assertFalse(roundState.roundLimitRaised(review));
        assertEquals(java.util.Optional.empty(), roundState.roundLimitHead(review));
    }

    private static String review() {
        return "review::TEST-POSTED/TEST-REPO#" + Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000);
    }

    private void append(String stream, long sequence, String type) {
        String sql = "INSERT INTO event_log (event_id, stream_id, sequence, event_type, payload, occurred_at)"
                + " VALUES (?, ?, ?, ?, ?, now())";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, stream);
            ps.setLong(3, sequence);
            ps.setString(4, type);
            ps.setBytes(5, "{}".getBytes(StandardCharsets.UTF_8));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("could not append a test event", e);
        }
    }
}
