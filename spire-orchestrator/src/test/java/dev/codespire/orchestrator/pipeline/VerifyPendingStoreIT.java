package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The verify hold on a real database (review quality 7c, V129): one winner between the answer and the deadline, the
 * held result read back whole, and stored encrypted.
 */
@QuarkusTest
class VerifyPendingStoreIT {

    @Inject
    VerifyPendingStore store;

    @Inject
    DataSource dataSource;

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private static ReviewGenerated generated(String reviewId) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), Severity.MAJOR, null,
                "TEST-secret-quote", null);
        return new ReviewGenerated(reviewId, 7, COMMIT,
                new ReviewResult(List.of(finding), "TEST-summary", ModelUsage.of("TEST-model", 10, 5)));
    }

    private static String reviewId() {
        return "review::TEST-WS/TEST-" + UUID.randomUUID() + "#7";
    }

    @Test
    void theAnswerReleasesOnceAndTheSweepThenFindsNothing() {
        String reviewId = reviewId();
        store.hold(generated(reviewId), 1, Instant.now().minusSeconds(1));

        assertTrue(store.release(reviewId, COMMIT, 1));
        assertFalse(store.release(reviewId, COMMIT, 1), "a redelivered answer does not win again");
        assertTrue(store.claimExpired(Instant.now()).stream()
                .noneMatch(e -> e.generated().reviewId().equals(reviewId)));
    }

    @Test
    void theSweepClaimsAfterTheDeadlineAndALateAnswerLoses() {
        String reviewId = reviewId();
        ReviewGenerated held = generated(reviewId);
        store.hold(held, 2, Instant.now().minusSeconds(1));

        List<VerifyPendingStore.Expired> claimed = store.claimExpired(Instant.now()).stream()
                .filter(e -> e.generated().reviewId().equals(reviewId)).toList();

        assertEquals(1, claimed.size());
        assertEquals(2, claimed.getFirst().run());
        assertEquals(held, claimed.getFirst().generated(), "read back whole");
        assertFalse(store.release(reviewId, COMMIT, 2), "the late answer finds nothing to post");
    }

    @Test
    void nothingIsClaimedBeforeTheDeadline() {
        String reviewId = reviewId();
        store.hold(generated(reviewId), 1, Instant.now().plusSeconds(3600));

        assertTrue(store.claimExpired(Instant.now()).stream()
                .noneMatch(e -> e.generated().reviewId().equals(reviewId)));
        assertTrue(store.release(reviewId, COMMIT, 1));
    }

    @Test
    void aSecondHoldOfTheSameRunKeepsTheFirstDeadline() {
        String reviewId = reviewId();
        store.hold(generated(reviewId), 1, Instant.now().minusSeconds(1));
        store.hold(generated(reviewId), 1, Instant.now().plusSeconds(3600));

        assertEquals(1, store.claimExpired(Instant.now()).stream()
                .filter(e -> e.generated().reviewId().equals(reviewId)).count());
    }

    @Test
    void theHeldResultIsStoredEncrypted() throws Exception {
        String reviewId = reviewId();
        store.hold(generated(reviewId), 1, Instant.now().plusSeconds(3600));

        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT generated FROM review_verify_pending WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertFalse(rs.getString(1).contains("TEST-secret-quote"), "findings quote the source: never plain");
            }
        }
        store.release(reviewId, COMMIT, 1);
    }
}
