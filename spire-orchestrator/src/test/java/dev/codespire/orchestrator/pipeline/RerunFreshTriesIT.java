package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Inject
    PostPendingStore posts;

    @Inject
    DomainEventSink sink;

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

        saga.on(postFault(dispatch(reviewId, pr, commit)));
        assertEquals(ReviewState.Status.FAILED, lifecycle.currentState(reviewId).status(), "every try is used");

        // What ReviewRerunService does for a person's Re-run on the same commit.
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, ReviewRerunService.RERUN, true));
        projection.markRerunStarted(reviewId, 2);
        assertEquals(1, projection.currentAttempt(reviewId), "the Re-run starts with every try");

        PostRun rerun = dispatch(reviewId, pr, commit);
        saga.on(postFault(rerun));
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status(),
                "one temporary fault does not end the Re-run");
        assertEquals(2, projection.currentAttempt(reviewId), "its second try is scheduled");

        posts.dispatched(rerun);
        CommentsPosted posted = new CommentsPosted(reviewId, pr, commit, "review:TEST-501", List.of(), List.of())
                .withPostedReview(ReviewVerdict.REQUEST_CHANGES, "TEST-501", "https://forge.example.test/TEST-501")
                .withRunToken(rerun.token());
        saga.on(posted);
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status(),
                "the failed dispatch cannot acknowledge its retry");
        saga.on(posted.withDispatchRevision(1));
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(reviewId).status());
    }

    @Test
    void lateSupersessionCannotBlockPostingOnTheSameHead() {
        long pr = ReviewFixtures.newPr();
        String reviewId = ReviewFixtures.reviewIdFor(pr);
        String commit = "TESTSHA" + pr;
        ReviewFixtures.seedReviewingReview(projection, pr);
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, "OPENED", false));
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, ReviewRerunService.RERUN, true));
        projection.markRerunStarted(reviewId, 2);
        PostRun rerun = dispatch(reviewId, pr, commit);

        // Replay the supersession between the original request (0) and its replacement (2).
        sink.on(EventEnvelope.domain(reviewId, 1, reviewId, null, new DomainEvent.ReviewSuperseded(commit)));
        saga.on(new CommentsPosted(reviewId, pr, commit, "review:TEST-502", List.of())
                .withRunToken(rerun.token()));
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(reviewId).status());
    }

    @Test
    void delayedTerminalEventsCannotEndOrRetireTheReplacementPost() {
        long pr = ReviewFixtures.newPr();
        String reviewId = ReviewFixtures.reviewIdFor(pr);
        String commit = "TESTSHA" + pr;
        ReviewFixtures.seedReviewingReview(projection, pr);
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, "OPENED", false));
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, ReviewRerunService.RERUN, true));
        projection.markRerunStarted(reviewId, 2);

        sink.on(EventEnvelope.domain(reviewId, 1, reviewId, null,
                new DomainEvent.ReviewFailedTerminally(commit, "generate")));
        PostRun rerun = dispatch(reviewId, pr, commit);
        sink.on(EventEnvelope.domain(reviewId, 1, reviewId, null, new DomainEvent.ReviewCancelled("STOPPED")));
        projection.claimRuns(Instant.EPOCH);
        assertTrue(posts.revision(rerun, 0));
        saga.on(new CommentsPosted(reviewId, pr, commit, "review:TEST-503", List.of())
                .withRunToken(rerun.token()));
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(reviewId).status());
    }

    private PostRun dispatch(String reviewId, long pr, String commit) {
        PostComments post = new PostComments(reviewId, ReviewFixtures.REPO_REF, pr, commit,
                new ReviewResult(List.of(), "TEST-summary", ModelUsage.of("TEST-model", 1, 1)), null)
                .withRunToken(projection.runTokenOf(reviewId).orElseThrow());
        assertTrue(posts.hold(post));
        PostRun run = PostRun.of(post);
        posts.dispatched(run);
        return run;
    }

    private static ReviewFailed postFault(PostRun run) {
        return new ReviewFailed(run.reviewId(), run.commit(), "post-comments", "TEST I/O failure", true, 1)
                .withRunToken(run.token());
    }
}
