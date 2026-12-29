package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A due retry (C8): a run whose post is held sends that post again with the credential packed now, while the review
 * still runs on that commit; a closed or moved-on review's held post is dropped. Any other run starts from the diff. A harness review's round never starts a second run, so a post failure retried from the diff waited for
 * ever (stukans/monorepo PR 2036, 2026-12-15).
 */
class ReviewRetrySchedulerTest {

    private static final RepoRef REPO = new RepoRef("TEST-ws", "TEST-repo");
    private static final String REVIEW_ID = ReviewIds.reviewId(REPO, 7L);
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final String RUN_TOKEN = "TEST-run";
    private static final int CLAIMED_ROUND = 1;

    private final List<ActionCommand> emitted = new ArrayList<>();
    private final List<String> asked = new ArrayList<>();
    private final List<String> released = new ArrayList<>();

    /** What the aggregate says: in progress on {@link #COMMIT} unless a test ends it. */
    private ReviewState.Status status = ReviewState.Status.REVIEWING;
    private String currentCommit = COMMIT;
    private int currentRound = CLAIMED_ROUND;
    /** False: the lock never runs its work, so what still happens was done without it. */
    private boolean lockIsFree = true;

    @Test
    void aHeldPostOfThisRunIsSentAgainWithTheCredentialOfNow() {
        ActionCommand.PostComments held = post().withScmCredential(null);

        scheduler(Optional.of(held)).dispatchDueRetries();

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

        scheduler(Optional.of(post())).dispatchDueRetries();

        assertTrue(emitted.isEmpty(), "nothing is posted on a closed pull request: " + emitted);
        assertEquals(List.of(REVIEW_ID), released);
    }

    /** The aggregate moved to another head: the held post belongs to an ended run. */
    @Test
    void aHeldPostOfAnotherHeadIsDroppedNotSent() {
        currentCommit = "fedcba9876543210fedcba9876543210fedcba98";

        scheduler(Optional.of(post())).dispatchDueRetries();

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertEquals(List.of(REVIEW_ID), released);
    }

    @Test
    void withNoHeldPostTheRetryStartsFromTheDiff() {
        scheduler(Optional.empty()).dispatchDueRetries();

        ActionCommand.FetchDiff fetch = assertInstanceOf(ActionCommand.FetchDiff.class, emitted.getFirst());
        assertEquals(1, emitted.size());
        assertEquals(COMMIT, fetch.commit());
    }

    /** The process stopped after it stored a new round of this commit: the header, and so the token, is the older round's. */
    @Test
    void sendsNothingForARoundThatALaterOneReplaced() {
        currentRound = CLAIMED_ROUND + 1;

        scheduler(Optional.of(post())).dispatchDueRetries();
        scheduler(Optional.empty()).dispatchDueRetries();

        assertTrue(emitted.isEmpty(), "neither the old post nor a start that skips the wait for the checks: " + emitted);
        assertTrue(released.isEmpty(), released.toString());
    }

    /** A re-run cannot start between the check of the round and the send. */
    @Test
    void sendsOnlyUnderTheRoundLock() {
        lockIsFree = false;

        scheduler(Optional.empty()).dispatchDueRetries();

        assertTrue(emitted.isEmpty(), emitted.toString());
    }

    private static ActionCommand.PostComments post() {
        return new ActionCommand.PostComments(REVIEW_ID, REPO, 7L, COMMIT,
                new ReviewResult(List.of(), "TEST-summary", ModelUsage.of("TEST-model", 1, 1)), "TEST-old")
                .withRunToken(RUN_TOKEN);
    }

    private ReviewRetryScheduler scheduler(Optional<ActionCommand.PostComments> held) {
        ReviewRetryScheduler scheduler = new ReviewRetryScheduler();
        scheduler.projection = new ReviewProjection() {
            @Override
            public Map<String, Integer> claimDueRetries(Instant now) {
                return Map.of(REVIEW_ID, CLAIMED_ROUND);
            }

            @Override
            public Optional<String> commitOf(String reviewId) {
                return Optional.of(COMMIT);
            }

            @Override
            public Optional<String> runTokenOf(String reviewId) {
                return Optional.of(RUN_TOKEN);
            }

            @Override
            public void rescheduleRetry(String reviewId, Integer round, Instant dueAt) {
                throw new AssertionError("the dispatch failed: " + reviewId);
            }
        };
        scheduler.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed");
            }
        };
        scheduler.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                emitted.add(command);
            }
        };
        scheduler.targets = new FixTargets() {
            @Override
            public boolean isUntrustedReview(String reviewId) {
                return false;
            }
        };
        scheduler.posts = new PostPendingStore() {
            @Override
            public Optional<ActionCommand.PostComments> heldFor(String reviewId, String commit, String runToken) {
                asked.add(reviewId + "|" + commit + "|" + runToken);
                return held;
            }

            @Override
            public void done(String reviewId) {
                released.add(reviewId);
            }
        };
        scheduler.lifecycle = new ReviewLifecycleService() {
            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, REPO, 7L, status, currentCommit, java.util.Set.of(), null,
                        java.util.Map.of(), java.util.Set.of(), currentRound);
            }
        };
        scheduler.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return lockIsFree ? work.get() : null;
            }
        };
        return scheduler;
    }
}
