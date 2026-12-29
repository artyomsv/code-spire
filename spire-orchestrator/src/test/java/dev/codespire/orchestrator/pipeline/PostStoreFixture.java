package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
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
import static org.junit.jupiter.api.Assertions.assertThrows;

abstract class PostStoreFixture {
    @Inject HeldPosts held;

    static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Inject
    PostPendingStore store;

    @Inject
    DataSource dataSource;

    final String fixtureId = "review::TEST-WS/TEST-" + UUID.randomUUID() + "#7";

    @AfterEach
    void removeTestRun() throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement posts = c.prepareStatement("DELETE FROM review_post_pending WHERE review_id = ?");
             PreparedStatement status = c.prepareStatement("DELETE FROM review_status WHERE review_id = ?")) {
            posts.setString(1, fixtureId);
            posts.executeUpdate();
            status.setString(1, fixtureId);
            status.executeUpdate();
        }
    }

    static PostComments post(String reviewId, String runToken, String message) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), Severity.MAJOR, null, message, null);
        return new PostComments(reviewId, ReviewIds.parse(reviewId).repo(), 7, COMMIT,
                new ReviewResult(List.of(finding), "TEST-summary", ModelUsage.of("TEST-model", 10, 5)),
                "TEST-credential")
                .withVerdict(ReviewVerdict.APPROVE, ReviewVerdict.APPROVE, true)
                .withRunToken(runToken)
                .withVerdictLabels(true);
    }

    @Inject ReviewProjection projection;
    @Inject EncryptionService encryption;

    PostComments start(String id) {
        projection.registerHeader(id, ReviewIds.parse(id).repo(), 7, "TEST-title", "alice", "TEST-id",
                "feature", "main", COMMIT, "https://example.test/pr/7", "github", "reviewing",
                ReviewProjection.STAGE_COMMENTS);
        return post(id, projection.runTokenOf(id).orElseThrow(), "TEST-plain-finding");
    }

    ReviewProjection.RetryClaim claim(String id, java.time.Instant now) {
        return projection.claimRuns(now).stream().filter(row -> row.reviewId().equals(id)).findFirst().orElseThrow();
    }

    void replacePayload(String id, String payload) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE review_post_pending SET post = ? WHERE review_id = ?")) {
            ps.setString(1, payload);
            ps.setString(2, id);
            assertEquals(1, ps.executeUpdate());
        }
    }

    Optional<String> stored(String reviewId) {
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
