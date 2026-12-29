package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection.RetryClaim;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A due retry (C8): a run whose post is held sends that post again with the credential packed now, while the review
 * still runs on that commit; a closed or moved-on review's held post is dropped. Any other run starts from the diff. A harness review's round never starts a second run, so a post failure retried from the diff waited for
 * ever (stukans/monorepo PR 2036, 2026-12-15).
 */
class ReviewRetrySchedulerTest extends RetrySchedulerFixture {

    @Test
    void continuationUsesTheClaimedRevisionAndFreshCredentialAfterRestart() {
        Instant due = Instant.parse("2026-12-24T12:01:00Z");
        ActionCommand.PostComments held = post().withScmCredential(null);
        for (Instant now : List.of(due.minusMillis(1), due)) {
            ReviewRetryScheduler restarted = scheduler(held);
            restarted.clock = java.time.Clock.fixed(now, java.time.ZoneOffset.UTC);
            restarted.projection = new ReviewProjection() {
                @Override public List<RetryClaim> claimRuns(Instant at) {
                    assertEquals(now, at);
                    return at.isBefore(due) ? List.of()
                            : List.of(new RetryClaim(REVIEW_ID, COMMIT, RUN_TOKEN, "pending", null, 3));
                }
            };
            restarted.dispatchDueRetries();
            if (now.isBefore(due)) assertTrue(emitted.isEmpty());
        }
        assertEquals(List.of(held.withDispatchRevision(3).withScmCredential("TEST-packed")), emitted);
    }

    @Test
    void aClaimFromAnotherRoundOnThisHeadNeverDispatches() {
        ReviewRetryScheduler scheduler = scheduler(post());
        scheduler.projection = new ReviewProjection() {
            @Override public List<RetryClaim> claimRuns(Instant now) {
                return List.of(new RetryClaim(REVIEW_ID, COMMIT, RUN_TOKEN, "pending", null, 4, 2));
            }
        };
        scheduler.dispatchDueRetries();
        assertTrue(asked.isEmpty());
        assertTrue(emitted.isEmpty());
        assertTrue(released.isEmpty());
    }

    @Test
    void aHeldPostOfThisRunIsSentAgainWithTheCredentialOfNow() {
        ActionCommand.PostComments held = post().withScmCredential(null);

        scheduler(held).dispatchDueRetries();

        ActionCommand.PostComments sent = assertInstanceOf(ActionCommand.PostComments.class, emitted.getFirst());
        assertEquals(1, emitted.size(), "the post alone: no FetchDiff starts the review again");
        assertEquals(held.withScmCredential("TEST-packed"), sent);
        assertEquals(List.of(REVIEW_ID + "|" + COMMIT + "|" + RUN_TOKEN), asked,
                "the held post is looked up for the review's current commit and run");
        assertTrue(released.isEmpty(), "a sent post stays held until CommentsPosted: " + released);
    }

    /** A close or a merge cancels the review: its held post must never reach the forge, and is dropped. */
    @Test
    void aHeldPostOfACancelledReviewIsDroppedNotSent() {
        status = ReviewState.Status.CANCELLED;

        scheduler(post()).dispatchDueRetries();

        assertTrue(emitted.isEmpty(), "nothing is posted on a closed pull request: " + emitted);
        assertEquals(List.of(REVIEW_ID), released);
    }

    /** The aggregate moved to another head: the held post belongs to an ended run. */
    @Test
    void aHeldPostOfAnotherHeadIsDroppedNotSent() {
        currentCommit = "fedcba9876543210fedcba9876543210fedcba98";

        scheduler(post()).dispatchDueRetries();

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertEquals(List.of(REVIEW_ID), released);
    }

    @Test
    void onlyAPrePostRetryStartsFromTheDiff() {
        phase = null;
        scheduler(null).dispatchDueRetries();

        ActionCommand.FetchDiff fetch = assertInstanceOf(ActionCommand.FetchDiff.class, emitted.getFirst());
        assertEquals(1, emitted.size());
        assertEquals(COMMIT, fetch.commit());
        assertEquals(claimedRound, fetch.run());
        assertTrue(deferred.isEmpty());
    }

    @Test
    void sendsTheRetryOfAHeaderWithNoRound() {
        claimedRound = 0;
        phase = null;
        scheduler(null).dispatchDueRetries();
        assertEquals(currentRound, assertInstanceOf(ActionCommand.FetchDiff.class, emitted.getFirst()).run());
    }

    @Test
    void sendsNothingWhenTheRoundIsReplacedBeforeTheLock() {
        beforeLock = () -> currentRound = 2;
        scheduler(post()).dispatchDueRetries();
        phase = null;
        scheduler(null).dispatchDueRetries();
        assertTrue(emitted.isEmpty());
        assertTrue(released.isEmpty());
        assertTrue(deferred.isEmpty());
    }

    @Test
    void keepsARetryThatCouldNotBePutBackForTheNextSweep() {
        ReviewRetryScheduler scheduler = scheduler(null);
        beforeLock = () -> { throw new IllegalStateException("TEST no lock"); };
        RetryClaim first = new RetryClaim(REVIEW_ID, COMMIT, RUN_TOKEN, null, null);
        RetryClaim second = new RetryClaim(ReviewIds.reviewId(REPO, 8L), COMMIT, RUN_TOKEN, null, null, 0, 1);
        ArrayDeque<List<RetryClaim>> sweeps = new ArrayDeque<List<RetryClaim>>(List.of(List.of(first, second), List.of()));
        AtomicBoolean down = new AtomicBoolean(true);
        scheduler.projection = new ReviewProjection() {
            @Override public List<RetryClaim> claimRuns(Instant now) { return sweeps.remove(); }
            @Override public void rescheduleRetry(RetryClaim claim, Instant dueAt) {
                if (down.getAndSet(false)) throw new IllegalStateException("TEST no database");
                deferred.add(claim);
            }
        };
        scheduler.dispatchDueRetries();
        assertEquals(List.of(second), deferred);
        scheduler.dispatchDueRetries();
        assertEquals(List.of(second, first), deferred);
    }

    @Test
    void doesNotPutASentRetryBackWhenTheLockFailsToEnd() {
        phase = null;
        afterLock = () -> { throw new IllegalStateException("TEST lock release failed"); };
        scheduler(null).dispatchDueRetries();
        assertEquals(1, emitted.size());
        assertTrue(deferred.isEmpty());
    }

    @Test
    void missingPayloadEndsTheRunWithoutGeneration() {
        scheduler(null).dispatchDueRetries();
        assertTrue(emitted.isEmpty());
        assertTrue(failures.getFirst().contains("missing"));
        assertInstanceOf(RecordCommand.RecordFailure.class, recorded.getFirst());
        assertTrue(deferred.isEmpty());
    }

    @Test
    void unreadablePayloadDoesNotRestartGeneration() {
        readFailure = new PostPendingStore.Unreadable();
        scheduler(null).dispatchDueRetries();
        assertTrue(emitted.isEmpty());
        assertTrue(failures.getFirst().contains("unreadable"));
        assertTrue(deferred.isEmpty());
    }

    @Test
    void transientStorageFailureRestoresOnlyTheClaimedRun() {
        readFailure = new IllegalStateException("database offline");
        scheduler(null).dispatchDueRetries();
        assertEquals(List.of(new RetryClaim(REVIEW_ID, COMMIT, RUN_TOKEN, phase, null, 0, claimedRound)), deferred);
        assertTrue(emitted.isEmpty());
        assertTrue(failures.isEmpty());
    }

    @Test
    void replacementOnSameHeadInvalidatesTheClaim() {
        token = "replacement";
        scheduler(post()).dispatchDueRetries();
        assertTrue(emitted.isEmpty());
        assertTrue(asked.isEmpty());
        assertTrue(released.isEmpty());
    }

}
