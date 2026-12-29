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
import dev.codespire.orchestrator.readmodel.DueRetries;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
<<<<<<< HEAD
import dev.codespire.orchestrator.readmodel.ReviewProjection.RetryClaim;
=======
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
>>>>>>> spire-base-1cff836e40eed4732f9d0020e870418c81932198
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final String OTHER_REVIEW_ID = ReviewIds.reviewId(REPO, 8L);
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final String RUN_TOKEN = "TEST-run";
    private static final int CLAIMED_ROUND = 1;

    private final List<ActionCommand> emitted = new ArrayList<>();
    private final List<String> asked = new ArrayList<>();
    private final List<String> released = new ArrayList<>();

    /** What the aggregate says: in progress on {@link #COMMIT} unless a test ends it. */
    private String phase = "pending";
    private String token = RUN_TOKEN;
    private RuntimeException readFailure;
    private final List<RetryClaim> deferred = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private final List<RecordCommand> recorded = new ArrayList<>();
    private ReviewState.Status status = ReviewState.Status.REVIEWING;
    private String currentCommit = COMMIT;
    private Integer claimedRound = CLAIMED_ROUND;
    private Integer currentRound = CLAIMED_ROUND;
    private final List<String> putBack = new ArrayList<>();

    @Test
    void continuationUsesTheClaimedRevisionAndFreshCredentialAfterRestart() {
        var due = Instant.parse("2026-12-24T12:01:00Z");
        var held = post().withScmCredential(null);
        for (var now : List.of(due.minusMillis(1), due)) {
            var restarted = scheduler(Optional.of(held));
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
        var scheduler = scheduler(Optional.of(post()));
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
    void onlyAPrePostRetryStartsFromTheDiff() {
        phase = null;
        scheduler(Optional.empty()).dispatchDueRetries();

        ActionCommand.FetchDiff fetch = assertInstanceOf(ActionCommand.FetchDiff.class, emitted.getFirst());
        assertEquals(1, emitted.size());
        assertEquals(COMMIT, fetch.commit());
        assertEquals(CLAIMED_ROUND, fetch.run(), "its result names the round that planned it");
        assertTrue(putBack.isEmpty(), putBack.toString());
    }

    /** The process stopped after it stored a new round of this commit: the header, and so the token, is the older round's. */
    @Test
    void sendsNothingForARoundThatALaterOneReplaced() {
        currentRound = CLAIMED_ROUND + 1;

        scheduler(Optional.of(post())).dispatchDueRetries();
        scheduler(Optional.empty()).dispatchDueRetries();

        assertTrue(emitted.isEmpty(), "neither the old post nor a start that skips the wait for the checks: " + emitted);
        assertTrue(released.isEmpty(), released.toString());
        assertTrue(putBack.isEmpty(), putBack.toString());
    }

    /** The re-run that got the round lock first replaced this round: the check is made under the lock, not before it. */
    @Test
    void sendsNothingWhenTheRoundIsReplacedBeforeTheLock() {
        ReviewRetryScheduler scheduler = scheduler(Optional.empty());
        scheduler.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                currentRound = CLAIMED_ROUND + 1;
                return work.get();
            }
        };

        scheduler.dispatchDueRetries();

        assertTrue(emitted.isEmpty(), emitted.toString());
    }

    /** A header from before rounds were stored has none: its retry goes on, and its result names the round of now. */
    @Test
    void sendsTheRetryOfAHeaderWithNoRound() {
        claimedRound = null;
        currentRound = null;

        scheduler(Optional.empty()).dispatchDueRetries();

        assertEquals(CLAIMED_ROUND, assertInstanceOf(ActionCommand.FetchDiff.class, emitted.getFirst()).run());
        assertTrue(putBack.isEmpty(), putBack.toString());
    }

    @Test
    void putsARetryBackThatWasNotSent() {
        ReviewRetryScheduler scheduler = scheduler(Optional.empty());
        scheduler.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                throw new IllegalStateException("TEST no lock");
            }
        };

        scheduler.dispatchDueRetries();

        assertEquals(List.of(REVIEW_ID + "|" + CLAIMED_ROUND), putBack);
    }

    /** The database is down for the first of two: the second is still handled, and the first is not forgotten. */
    @Test
    void keepsARetryThatCouldNotBePutBackForTheNextSweep() {
        ReviewRetryScheduler scheduler = scheduler(Optional.empty());
        scheduler.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                throw new IllegalStateException("TEST no lock");
            }
        };
        Map<String, Integer> two = new LinkedHashMap<>();
        two.put(REVIEW_ID, null);
        two.put(OTHER_REVIEW_ID, CLAIMED_ROUND);
        Deque<Map<String, Integer>> sweeps = new ArrayDeque<>(List.of(two, Map.of()));
        AtomicBoolean down = new AtomicBoolean(true);
        scheduler.retries = new DueRetries() {
            @Override
            public Map<String, Integer> claim(Instant now) {
                return sweeps.remove();
            }

            @Override
            public void putBack(String reviewId, Integer round, Instant dueAt) {
                if (down.getAndSet(false)) throw new IllegalStateException("TEST no database");
                putBack.add(reviewId + "|" + round);
            }
        };

        scheduler.dispatchDueRetries();
        assertEquals(List.of(OTHER_REVIEW_ID + "|" + CLAIMED_ROUND), putBack);
        scheduler.dispatchDueRetries();
        assertEquals(List.of(OTHER_REVIEW_ID + "|" + CLAIMED_ROUND, REVIEW_ID + "|null"), putBack);
    }

    /** The command is out: a second one five seconds later would run beside it. */
    @Test
    void doesNotPutASentRetryBackWhenTheLockFailsToEnd() {
        ReviewRetryScheduler scheduler = scheduler(Optional.empty());
        scheduler.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                work.get();
                throw new IllegalStateException("TEST the commit of the lock failed");
            }
        };

        scheduler.dispatchDueRetries();

        assertEquals(1, emitted.size());
        assertTrue(putBack.isEmpty(), putBack.toString());
    }

    @Test
    void missingPayloadEndsTheRunWithoutGeneration() {
        scheduler(Optional.empty()).dispatchDueRetries();
        assertTrue(emitted.isEmpty());
        assertTrue(failures.getFirst().contains("missing"));
        assertInstanceOf(RecordCommand.RecordFailure.class, recorded.getFirst());
        assertTrue(deferred.isEmpty());
    }

    @Test
    void unreadablePayloadDoesNotRestartGeneration() {
        readFailure = new PostPendingStore.Unreadable();
        scheduler(Optional.empty()).dispatchDueRetries();
        assertTrue(emitted.isEmpty());
        assertTrue(failures.getFirst().contains("unreadable"));
        assertTrue(deferred.isEmpty());
    }

    @Test
    void transientStorageFailureRestoresOnlyTheClaimedRun() {
        readFailure = new IllegalStateException("database offline");
        scheduler(Optional.empty()).dispatchDueRetries();
        assertEquals(List.of(new RetryClaim(REVIEW_ID, COMMIT, RUN_TOKEN, phase, null)), deferred);
        assertTrue(emitted.isEmpty());
        assertTrue(failures.isEmpty());
    }

    @Test
    void replacementOnSameHeadInvalidatesTheClaim() {
        token = "replacement";
        scheduler(Optional.of(post())).dispatchDueRetries();
        assertTrue(emitted.isEmpty());
        assertTrue(asked.isEmpty());
        assertTrue(released.isEmpty());
    }

    private static ActionCommand.PostComments post() {
        return new ActionCommand.PostComments(REVIEW_ID, REPO, 7L, COMMIT,
                new ReviewResult(List.of(), "TEST-summary", ModelUsage.of("TEST-model", 1, 1)), "TEST-old")
                .withRunToken(RUN_TOKEN);
    }

    private ReviewRetryScheduler scheduler(Optional<ActionCommand.PostComments> held) {
        ReviewRetryScheduler scheduler = new ReviewRetryScheduler();
<<<<<<< HEAD
        scheduler.projection = projection();
=======
        scheduler.projection = new ReviewProjection() {
            @Override
            public Optional<String> commitOf(String reviewId) {
                return Optional.of(COMMIT);
            }

            @Override
            public Optional<String> runTokenOf(String reviewId) {
                return Optional.of(RUN_TOKEN);
            }
        };
        scheduler.retries = new DueRetries() {
            @Override
            public Map<String, Integer> claim(Instant now) {
                return Collections.singletonMap(REVIEW_ID, claimedRound);
            }

            @Override
            public boolean isCurrent(String reviewId, Integer round) {
                return Objects.equals(round, currentRound);
            }

            @Override
            public void putBack(String reviewId, Integer round, Instant dueAt) {
                putBack.add(reviewId + "|" + round);
            }
        };
>>>>>>> spire-base-1cff836e40eed4732f9d0020e870418c81932198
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
        scheduler.posts = store(held);
        scheduler.lifecycle = lifecycle();
        return scheduler;
    }

    private ReviewProjection projection() {
        return new ReviewProjection() {
            @Override
            public List<RetryClaim> claimRuns(Instant now) {
                return List.of(new RetryClaim(REVIEW_ID, COMMIT, RUN_TOKEN, phase, null));
            }

            @Override
            public void rescheduleRetry(RetryClaim claim, Instant dueAt) {
                deferred.add(claim);
            }
        };
    }

    private PostPendingStore store(Optional<ActionCommand.PostComments> held) {
        return new PostPendingStore() {
            @Override void underLock(String id, Runnable work) { work.run(); }
            @Override boolean current(RetryClaim due) { return token.equals(due.token()); }
            @Override void dispatched(PostRun run) { assertEquals(RUN_TOKEN, run.token()); }
            @Override void discard(PostRun run) { released.add(run.reviewId()); }

            @Override
            Optional<ActionCommand.PostComments> heldFor(PostRun run) {
                asked.add(run.reviewId() + "|" + run.commit() + "|" + run.token());
                if (readFailure != null) throw readFailure;
                return held;
            }

            @Override
            boolean fail(PostRun run, String note) {
                failures.add(note);
                return true;
            }
        };
    }

    private ReviewLifecycleService lifecycle() {
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String id, RecordCommand command) {
                recorded.add(command);
                return List.of();
            }

            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, REPO, 7L, status, currentCommit, java.util.Set.of(), null,
                        java.util.Map.of(), java.util.Set.of(), CLAIMED_ROUND);
            }
        };
        scheduler.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
    }
}
