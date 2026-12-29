package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWait;
import dev.codespire.orchestrator.review.checks.ChecksWaitStore;
import dev.codespire.orchestrator.review.checks.RevivalHeader;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a round leaves behind when a later round of the same commit starts (artyomsv/code-spire#783): its late post and its
 * planned retry. The aggregate checks the commit only, so both must be told apart by the round. The real row is used.
 */
@QuarkusTest
class EarlierRoundLeftoversIT {

    private static final int OLDER = 1;
    private static final int LATER = 2;
    /** Beyond the horizon of the live sweep, which must not take the retry first. */
    private static final Instant FAR = Instant.now().plus(Duration.ofDays(2));

    @Inject
    ResultSaga saga;

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ChecksWaitStore waits;

    @Inject
    RevivalHeader revivals;

    private long pr;
    private String reviewId;
    private String commit;

    @BeforeEach
    void seedTheOlderRoundAndStoreTheLater() {
        pr = ReviewFixtures.newPr();
        reviewId = ReviewFixtures.reviewIdFor(pr);
        commit = "TESTSHA" + pr;
        ReviewFixtures.seedReviewingReview(projection, pr);
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, "OPENED", false));
        projection.markRerunStarted(reviewId, OLDER);
        projection.scheduleRetry(reviewId, 2, "TEST waits", FAR.minusSeconds(1));
        assertFalse(projection.headerIsBehind(reviewId));
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, ReviewRerunService.RERUN, true));
    }

    @Test
    void completesTheLaterRoundOnlyWithItsOwnPost() {
        String older = projection.runTokenOf(reviewId).orElseThrow();
        saga.on(posted(older));
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status(), "the header still has the older token");

        projection.markRerunStarted(reviewId, LATER);
        saga.on(posted(older));
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status());
        saga.on(posted(projection.runTokenOf(reviewId).orElseThrow()));
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(reviewId).status());
    }

    @Test
    void namesTheRoundOfAClaimedRetryAndNeverGivesItToALaterOne() {
        assertEquals(OLDER, projection.claimDueRetries(FAR).get(reviewId));
        projection.markRerunStarted(reviewId, LATER);
        projection.rescheduleRetry(reviewId, OLDER, FAR.minusSeconds(1));
        assertFalse(projection.claimDueRetries(FAR).containsKey(reviewId), "its dispatch failed after the later round started");
        projection.rescheduleRetry(reviewId, LATER, FAR.minusSeconds(1));
        assertTrue(projection.claimDueRetries(FAR).containsKey(reviewId));
    }

    /** Every write that gives a header its round. */
    enum HeaderWrite { RERUN, PUSH, REVIVAL, WAIT_FOR_CHECKS }

    @ParameterizedTest
    @EnumSource(HeaderWrite.class)
    void dropsThePlannedRetryWhenTheLaterRoundGetsItsHeader(HeaderWrite write) {
        writeHeader(write);
        assertFalse(projection.headerIsBehind(reviewId));
        assertFalse(projection.claimDueRetries(FAR).containsKey(reviewId));
    }

    private void writeHeader(HeaderWrite write) {
        switch (write) {
            case RERUN -> projection.markRerunStarted(reviewId, LATER);
            case PUSH -> projection.registerRunHeader(new ReviewProjection.RunHeader(reviewId, LATER,
                    ReviewIds.parse(reviewId).repo(), pr, "TEST-title", "TEST-author", "TEST-author-id", "TEST-source",
                    "TEST-target", commit, "https://forge.example.test/" + pr, "github"));
            case REVIVAL -> revivals.start(new RevivalHeader.Round(reviewId, commit, LATER), "TEST-note");
            case WAIT_FOR_CHECKS -> {
                ChecksWait wait = ChecksWait.admitted(new ChecksWait.Run(reviewId, commit, LATER), UUID.randomUUID());
                waits.register(wait);
                assertTrue(waits.ready(wait.run()));
            }
        }
    }

    private CommentsPosted posted(String token) {
        return new CommentsPosted(reviewId, pr, commit, "review:TEST-783", List.of(), List.of()).withRunToken(token);
    }
}
