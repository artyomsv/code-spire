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
 * The verify post obligation on a real database (review quality 7c, V129): one winner between the answer and the
 * deadline, the row kept until the post is done, a lapsed lease handed out again, and the results stored encrypted.
 */
@QuarkusTest
class VerifyPendingStoreIT {

    @Inject
    VerifyPendingStore store;

    @Inject
    DataSource dataSource;

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private static ReviewGenerated generated(String reviewId, String message) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), Severity.MAJOR, null, message, null);
        return new ReviewGenerated(reviewId, 7, COMMIT,
                new ReviewResult(List.of(finding), "TEST-summary", ModelUsage.of("TEST-model", 10, 5)));
    }

    private static String reviewId() {
        return "review::TEST-WS/TEST-" + UUID.randomUUID() + "#7";
    }

    private List<VerifyPendingStore.Due> dueOf(String reviewId, Instant now) {
        return store.claimDue(now, now.plusSeconds(120)).stream()
                .filter(d -> d.post().reviewId().equals(reviewId)).toList();
    }

    @Test
    void theAnswerWinsAndTheDeadlineThenCannot() {
        String reviewId = reviewId();
        store.hold(generated(reviewId, "TEST-original"), 1, Instant.now().plusSeconds(3600));

        assertTrue(store.claimForAnswer(generated(reviewId, "TEST-verified"), 1, Instant.now().plusSeconds(120)));
        assertTrue(store.claimForAnswer(generated(reviewId, "TEST-verified"), 1, Instant.now().plusSeconds(120)),
                "a redelivered answer before done resumes its own post");

        List<VerifyPendingStore.Due> due = dueOf(reviewId, Instant.now().plusSeconds(200));
        assertEquals(1, due.size(), "a won post whose lease lapsed is handed out again");
        assertEquals(VerifyPendingStore.Winner.ANSWER, due.getFirst().winner());
        assertEquals("TEST-verified", due.getFirst().post().result().findings().getFirst().message());
        store.done(reviewId, COMMIT, 1);
    }

    @Test
    void theDeadlineWinsAndALateAnswerCannot() {
        String reviewId = reviewId();
        ReviewGenerated original = generated(reviewId, "TEST-original");
        store.hold(original, 2, Instant.now().minusSeconds(1));

        List<VerifyPendingStore.Due> due = dueOf(reviewId, Instant.now());
        assertEquals(1, due.size());
        assertEquals(VerifyPendingStore.Winner.DEADLINE, due.getFirst().winner());
        assertEquals(2, due.getFirst().run());
        assertEquals(original, due.getFirst().post(), "read back whole");
        assertFalse(store.claimForAnswer(generated(reviewId, "TEST-verified"), 2, Instant.now().plusSeconds(120)));
        store.done(reviewId, COMMIT, 2);
    }

    @Test
    void aClaimedRowIsLeasedAndHandedOutAgainOnlyWhenTheLeaseEnds() {
        String reviewId = reviewId();
        store.hold(generated(reviewId, "TEST"), 1, Instant.now().minusSeconds(1));
        Instant now = Instant.now();

        assertEquals(1, dueOf(reviewId, now).size());
        assertEquals(0, dueOf(reviewId, now.plusSeconds(60)).size(), "leased: a crash before the post is not lost");
        assertEquals(1, dueOf(reviewId, now.plusSeconds(121)).size(), "and handed out after the lease");
        store.done(reviewId, COMMIT, 1);
        assertEquals(0, dueOf(reviewId, now.plusSeconds(10_000)).size(), "done removes it");
    }

    @Test
    void nothingIsHandedOutBeforeTheDeadline() {
        String reviewId = reviewId();
        store.hold(generated(reviewId, "TEST"), 1, Instant.now().plusSeconds(3600));

        assertEquals(0, dueOf(reviewId, Instant.now()).size());
        store.done(reviewId, COMMIT, 1);
    }

    @Test
    void aSecondHoldOfTheSameRunKeepsTheFirst() {
        String reviewId = reviewId();
        store.hold(generated(reviewId, "TEST-first"), 1, Instant.now().minusSeconds(1));
        store.hold(generated(reviewId, "TEST-second"), 1, Instant.now().plusSeconds(3600));

        List<VerifyPendingStore.Due> due = dueOf(reviewId, Instant.now());
        assertEquals(1, due.size());
        assertEquals("TEST-first", due.getFirst().post().result().findings().getFirst().message());
        store.done(reviewId, COMMIT, 1);
    }

    @Test
    void theResultsAreStoredEncrypted() throws Exception {
        String reviewId = reviewId();
        store.hold(generated(reviewId, "TEST-secret-quote"), 1, Instant.now().plusSeconds(3600));
        store.claimForAnswer(generated(reviewId, "TEST-secret-answer"), 1, Instant.now().plusSeconds(120));

        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT generated, post FROM review_verify_pending WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertFalse(rs.getString(1).contains("TEST-secret-quote"), "findings quote the source: never plain");
                assertFalse(rs.getString(2).contains("TEST-secret-answer"), rs.getString(2));
            }
        }
        store.done(reviewId, COMMIT, 1);
    }
}
