package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A Re-run starts with every automatic try (artyomsv/code-spire#727). On artyomsv/code-spire#720 it took over the ten
 * tries of the round before, so one lost answer of the forge ended a new paid review. The real row and the real
 * aggregate are used, because the fault was in what the row kept from one run to the next.
 */
@QuarkusTest
class RerunFreshTriesIT {

    @Inject
    ResultSaga saga;

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewPolicy policy;

    @BeforeEach
    void aReviewerAccountIsSelected() {
        QuarkusMock.installMockForType(new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed");
            }
        }, WorkerCredentials.class);
    }

    @Test
    void aRerunAfterTheLastTryIsRetriedAndCompletes() {
        long pr = ReviewFixtures.newPr();
        String reviewId = ReviewFixtures.reviewIdFor(pr);
        String commit = "TESTSHA" + pr;
        ReviewFixtures.seedReviewingReview(projection, pr);
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, "OPENED", false));
        projection.scheduleRetry(reviewId, policy.maxAttempts(), "TEST the last try", Instant.now().plusSeconds(3600));

        saga.on(postFault(reviewId, commit));
        assertEquals(ReviewState.Status.FAILED, lifecycle.currentState(reviewId).status(), "every try is used");

        // What ReviewRerunService does for a person's Re-run on the same commit.
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, ReviewRerunService.RERUN, true));
        projection.markRerunStarted(reviewId, 2);
        assertEquals(1, projection.currentAttempt(reviewId), "the Re-run starts with every try");

        saga.on(postFault(reviewId, commit));
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status(),
                "one temporary fault does not end the Re-run");
        assertEquals(2, projection.currentAttempt(reviewId), "its second try is scheduled");

        saga.on(new CommentsPosted(reviewId, pr, commit, "review:TEST-501", List.of(), List.of())
                .withPostedReview(ReviewVerdict.REQUEST_CHANGES, "TEST-501", "https://forge.example.test/TEST-501")
                .withRunToken(projection.runTokenOf(reviewId).orElseThrow()));
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(reviewId).status());
    }

    private static ReviewFailed postFault(String reviewId, String commit) {
        return new ReviewFailed(reviewId, commit, "post-comments", "TEST I/O failure", true, 1);
    }
}
