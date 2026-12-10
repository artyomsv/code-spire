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
