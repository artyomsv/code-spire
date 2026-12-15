package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A review's held post on a real database (V142): read back whole with no credential, only for its own commit and run,
 * replaced by a later post, gone once done, and stored encrypted.
 */
@QuarkusTest
class PostPendingStoreIT {

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Inject
    PostPendingStore store;

    @Inject
    DataSource dataSource;

    private static String reviewId() {
        return "review::TEST-WS/TEST-" + UUID.randomUUID() + "#7";
    }

    private static PostComments post(String reviewId, String runToken, String message) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), Severity.MAJOR, null, message, null);
        return new PostComments(reviewId, new RepoRef("TEST-WS", "TEST-repo"), 7, COMMIT,
                new ReviewResult(List.of(finding), "TEST-summary", ModelUsage.of("TEST-model", 10, 5)),
                "TEST-credential")
                .withVerdict(ReviewVerdict.APPROVE, ReviewVerdict.APPROVE, true)
                .withRunToken(runToken)
                .withVerdictLabels(true);
    }

    @Test
    void aHeldPostReadsBackWholeWithNoCredential() {
        String reviewId = reviewId();
        PostComments sent = post(reviewId, "TEST-run-1", "TEST-message");
        store.hold(sent);

        assertEquals(Optional.of(sent.withScmCredential(null)), store.heldFor(reviewId, COMMIT, "TEST-run-1"));
        store.done(reviewId);
    }

    @Test
    void anotherRunOrCommitFindsNothing() {
        String reviewId = reviewId();
        store.hold(post(reviewId, "TEST-run-1", "TEST-message"));

        assertTrue(store.heldFor(reviewId, COMMIT, "TEST-run-2").isEmpty(), "a re-run's token");
        assertTrue(store.heldFor(reviewId, "fedcba9876543210fedcba9876543210fedcba98", "TEST-run-1").isEmpty(),
                "another head");
        store.done(reviewId);
    }

    @Test
    void aLaterPostReplacesTheEarlierOne() {
        String reviewId = reviewId();
        store.hold(post(reviewId, "TEST-run-1", "TEST-first"));
        store.hold(post(reviewId, "TEST-run-2", "TEST-second"));

        assertTrue(store.heldFor(reviewId, COMMIT, "TEST-run-1").isEmpty());
        assertEquals("TEST-second", store.heldFor(reviewId, COMMIT, "TEST-run-2").orElseThrow()
                .findings().findings().getFirst().message());
        store.done(reviewId);
    }

    @Test
    void doneLeavesNothingHeld() {
        String reviewId = reviewId();
        store.hold(post(reviewId, "TEST-run-1", "TEST-message"));

        store.done(reviewId);

        assertTrue(store.heldFor(reviewId, COMMIT, "TEST-run-1").isEmpty());
    }

    @Test
    void aPostWithNoRunTokenIsNotHeld() {
        String reviewId = reviewId();
        store.hold(post(reviewId, null, "TEST-message"));

        assertFalse(stored(reviewId).isPresent());
    }

    @Test
    void theFindingsAndTheCredentialAreNotStoredInPlainText() {
        String reviewId = reviewId();
        store.hold(post(reviewId, "TEST-run-1", "TEST-plain-finding"));

        String column = stored(reviewId).orElseThrow();
        assertFalse(column.contains("TEST-plain-finding"), "the finding is encrypted");
        assertFalse(column.contains("TEST-credential"), "the credential is encrypted, and is not held at all");
        store.done(reviewId);
    }

    private Optional<String> stored(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT post FROM review_post_pending WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
