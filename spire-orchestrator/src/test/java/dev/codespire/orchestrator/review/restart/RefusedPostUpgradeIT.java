package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which reviews that failed before the correction are started again (artyomsv/code-spire#721), over the real rows. */
@QuarkusTest
class RefusedPostUpgradeIT {

    private static final String NOTE = "Failed at post-comments after 10 attempts (retry budget exhausted).";
    private static final String REFUSED = "GitHub API POST /repos/TEST-WS/TEST-REPO/pulls/1/reviews failed with HTTP 403:"
            + " {\"message\":\"You have exceeded a secondary rate limit\"}";

    @Inject
    RefusedPostUpgrade upgrade;

    @Inject
    ReviewRestartStore store;

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    DataSource dataSource;

    private String reviewId;
    private String commit;

    @BeforeEach
    void aReviewInProgress() throws SQLException {
        long pr = ReviewFixtures.newPr();
        reviewId = ReviewFixtures.reviewIdFor(pr);
        commit = "TESTSHA" + pr;
        ReviewFixtures.seedReviewingReview(projection, pr);
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, "OPENED", false));
        execute("UPDATE review_status SET run_round = 1 WHERE review_id = ?");
    }

    /** The round moves on between the scan and the restart: the refusal of round 1 says nothing about round 2. */
    @Test
    void theRefusalOfAnEarlierRoundStartsNothing() throws SQLException {
        failed(NOTE, REFUSED);
        execute("UPDATE review_status SET run_round = 2 WHERE review_id = ?");

        upgrade.onStart(null);
        assertTrue(store.find(reviewId).isEmpty(), "no restart of " + reviewId);
    }

    @Test
    void aReviewTheForgeRefusedIsScheduledOnce() throws SQLException {
        failed(NOTE, REFUSED);

        upgrade.onStart(null);
        ReviewRestart restart = restart();
        assertEquals(commit, restart.head());
        assertEquals(1, restart.number());
        assertEquals(State.SCHEDULED, restart.state());

        assertTrue(store.end(restart, ReviewRestart.EndReason.CANCELLED));
        upgrade.onStart(null);
        assertEquals(State.ENDED, restart().state(), "the next start leaves a cancelled one alone");
    }

    /** Such a review may be on the forge, so a new round could post a second one. */
    @Test
    void aPostWithALostAnswerIsLeftAlone() throws SQLException {
        failed(NOTE, "The forge did not confirm the post of the review (HttpTimeoutException), and no look found it");
        assertLeftAlone();
    }

    @Test
    void aFailureOfAnotherStepIsLeftAlone() throws SQLException {
        failed("Failed at generate after 10 attempts (retry budget exhausted).", REFUSED);
        assertLeftAlone();
    }

    /** Archiving and restoring a review moves its row's time, never the time of its failure. */
    @Test
    void anOldFailureOfARowThatChangedTodayIsLeftAlone() throws SQLException {
        failed(NOTE, REFUSED);
        execute("UPDATE event_log SET recorded_at = now() - interval '8 days' WHERE stream_id = ?");
        execute("UPDATE review_status SET updated_at = now() WHERE review_id = ?");
        assertLeftAlone();
    }

    /** The words of the client's own failure: a refusal of another call, or for a missing permission, is not one. */
    @Test
    void onlyARateLimitOfTheReviewItselfIsARefusal() {
        assertTrue(RefusedPostUpgrade.isRefusedReview(REFUSED));
        assertTrue(RefusedPostUpgrade.isRefusedReview(REFUSED.replace("HTTP 403", "HTTP 429")));
        assertFalse(RefusedPostUpgrade.isRefusedReview(REFUSED.replace("rate limit", "permission")));
        assertFalse(RefusedPostUpgrade.isRefusedReview(REFUSED.replace("/reviews failed", "/comments failed")));
        assertFalse(RefusedPostUpgrade.isRefusedReview(REFUSED.replace("API POST", "API GET")));
        assertFalse(RefusedPostUpgrade.isRefusedReview(REFUSED.replace("HTTP 403", "HTTP 502")));
    }

    private void failed(String note, String error) {
        projection.projectTerminalFailure(reviewId, ReviewProjection.STAGE_COMMENTS, note, error);
        lifecycle.handle(reviewId, new RecordCommand.RecordFailure(commit, "post-comments", false));
    }

    private void assertLeftAlone() throws SQLException {
        assertTrue(upgrade.refused().stream().noneMatch(refused -> refused.reviewId().equals(reviewId)), reviewId);
        upgrade.onStart(null);
        assertTrue(store.find(reviewId).isEmpty(), "no restart of " + reviewId);
    }

    private ReviewRestart restart() {
        return store.find(reviewId).orElseThrow(() -> new AssertionError("no restart of " + reviewId));
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, reviewId);
            assertTrue(statement.executeUpdate() > 0, sql);
        }
    }
}
