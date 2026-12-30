package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewFailurePhase;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.CurrentRunHeader;
import dev.codespire.orchestrator.readmodel.DueRetries;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWait;
import dev.codespire.orchestrator.review.checks.ChecksWaitStore;
import dev.codespire.orchestrator.review.checks.RevivalHeader;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a round leaves behind when a later round of the same commit starts (artyomsv/code-spire#783): its late steps, its late
 * post and its planned retry. The aggregate checks the commit only, so both must be told apart by the round. The real row is used.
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
    PostPendingStore posts;

    @Inject
    ReviewProjection projection;

    @Inject
    DueRetries retries;

    @Inject
    CurrentRunHeader header;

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
        assertFalse(header.isReplaced(reviewId, token()));
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, ReviewRerunService.RERUN, true));
    }

    @Test
    void completesTheLaterRoundOnlyWithItsOwnPost() {
        String older = token();
        holdPost();
        saga.on(posted(older));
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status(), "the header still has the older token");

        projection.markRerunStarted(reviewId, LATER);
        saga.on(posted(older));
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status());
        holdPost();
        saga.on(posted(token()));
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(reviewId).status());
    }

    @Test
    void namesTheRoundOfAClaimedRetryAndNeverGivesItToALaterOne() {
        assertEquals(OLDER, retries.claim(FAR).get(reviewId));
        assertFalse(retries.isCurrent(reviewId, OLDER), "the later round is stored, its header is not");
        projection.markRerunStarted(reviewId, LATER);
        retries.putBack(reviewId, OLDER, FAR.minusSeconds(1));
        assertFalse(retries.claim(FAR).containsKey(reviewId), "its dispatch failed after the later round started");
        retries.putBack(reviewId, LATER, FAR.minusSeconds(1));
        assertTrue(retries.claim(FAR).containsKey(reviewId));
    }

    /** The claim is stored first, and it is the only permit: without it the review would wait for ever. */
    @Test
    void keepsTheClaimWhenItsNoticeFails() {
        QuarkusMock.installMockForType(new ReviewProjection() {
            @Override
            public void broadcast(String changed) {
                throw new IllegalStateException("TEST no notice");
            }
        }, ReviewProjection.class);

        assertEquals(OLDER, retries.claim(FAR).get(reviewId));
    }

    /** A header from before rounds were stored: its retry is its own until a round takes the header. */
    @Test
    void takesTheRetryOfAHeaderWithNoRoundUntilARoundTakesIt() {
        long legacy = ReviewFixtures.newPr();
        String legacyId = ReviewFixtures.reviewIdFor(legacy);
        ReviewFixtures.seedReviewingReview(projection, legacy);
        projection.scheduleRetry(legacyId, 2, "TEST waits", FAR.minusSeconds(1));

        Map<String, Integer> claimed = retries.claim(FAR);

        assertTrue(claimed.containsKey(legacyId));
        assertNull(claimed.get(legacyId));
        assertTrue(retries.isCurrent(legacyId, null));
        projection.markRerunStarted(legacyId, OLDER);
        assertFalse(retries.isCurrent(legacyId, null));
    }

    /** A refusal of the older post would end the later round and plan one more. */
    @Test
    void keepsTheLaterRoundWhenAnOlderPostFails() {
        saga.on(new ReviewFailed(reviewId, commit, ReviewFailurePhase.POST_REFUSED, "TEST-limit", false, 1)
                .withPosting(token(), null));

        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status());
    }

    /** The later round may wait for its checks: a step of the older one must neither start nor end it. */
    @Test
    void dropsTheStepsOfTheOlderRound() {
        List<ActionCommand> sent = new ArrayList<>();
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                sent.add(command);
            }
        }, CommandsEmitter.class);

        saga.on(diff().withRun(OLDER));
        saga.on(new ContextAssembled(reviewId, pr, commit, null, Set.of(), Set.of()).withRun(OLDER));
        saga.on(new ReviewFailed(reviewId, commit, "fetch-diff", "TEST-fault", false, 1).withRun(OLDER));

        assertTrue(sent.isEmpty(), sent.toString());
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(reviewId).status());

        saga.on(diff().withRun(LATER));
        assertEquals(LATER, assertInstanceOf(ActionCommand.GatherContext.class, sent.getFirst()).run());
    }

    private DiffFetched diff() {
        return new DiffFetched(reviewId, pr, commit, 1, List.of("java"), 10, false, Set.of(), null);
    }

    private String token() {
        return projection.runTokenOf(reviewId).orElseThrow();
    }

    /** Every write that gives a header its round. */
    enum HeaderWrite { RERUN, PUSH, REVIVAL, WAIT_FOR_CHECKS }

    @ParameterizedTest
    @EnumSource(HeaderWrite.class)
    void dropsThePlannedRetryWhenTheLaterRoundGetsItsHeader(HeaderWrite write) {
        writeHeader(write);
        assertFalse(header.isReplaced(reviewId, token()));
        assertTrue(retries.isCurrent(reviewId, LATER));
        assertFalse(retries.claim(FAR).containsKey(reviewId));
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

    private void holdPost() {
        PostComments pending = new PostComments(reviewId, ReviewFixtures.REPO_REF, pr, commit,
                new ReviewResult(List.of(), "TEST-summary", ModelUsage.of("TEST-model", 1, 1)), null)
                .withRunToken(token());
        assertTrue(posts.hold(pending));
        posts.dispatched(PostRun.of(pending));
    }

    private CommentsPosted posted(String token) {
        return new CommentsPosted(reviewId, pr, commit, "review:TEST-783", List.of(), List.of()).withRunToken(token);
    }
}
