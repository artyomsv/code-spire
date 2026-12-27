package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.ws.rs.ClientErrorException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A forced re-run appends its round and replaces the review's run token under the review's round lock (review of PR
 * #368, code-quality/H-1). A harness outcome reads its round and takes its effects under the same lock, so round 1's
 * answer is never applied with round 2's number and token. Hand-written fakes, as {@code ArchivedReviewGateTest} has;
 * every method the re-run reaches is overridden, because an un-overridden one opens a real database (CLAUDE.md).
 */
class ReviewRerunRoundLockTest {

    private static final String REVIEW_ID = ReviewIds.reviewId(new RepoRef("TEST-WS", "TEST-REPO"), 7L);

    private final List<String> steps = new ArrayList<>();

    private boolean starts = true;

    /** What the review row says about provenance; the re-run forwards it to the worker (step 8b). */
    private boolean untrusted;

    private final List<ActionCommand.FetchDiff> fetches = new ArrayList<>();

    /** What the review row says about the pull request; a re-run reviews only an open one (spired.dev #468). */
    private String prState = "OPEN";

    /** What another holder of the round lock does before this one gets it. */
    private Runnable whileWaiting = () -> { };

    private final List<String> clearedClaims = new ArrayList<>();

    private final List<String> restartCalls = new ArrayList<>();

    /** The trigger the admitted request must carry. */
    private String expectedTrigger = "rerun";

    /**
     * Slice 4: Re-run as full review starts the round count again before its request, under the round lock, so a
     * forced request that is always admitted, or a crash between the two, still leaves round 1 for the next run.
     */
    @Test
    void aFullRerunResetsTheRoundCountBeforeItsRequest() {
        expectedTrigger = "rerun_full";

        assertTrue(service().rerunFull("TEST-WS", "TEST-REPO", 7L));

        assertEquals(List.of("lock " + REVIEW_ID, "reset", "request", "run token", "unlock", "fetch"), steps);
    }

    /** A person's Re-run ends the automatic restarts: a later failure counts from the start. */
    @Test
    void aRerunForgetsTheAutomaticRestarts() {
        assertTrue(service().rerun("TEST-WS", "TEST-REPO", 7L));

        assertEquals(List.of("forget"), restartCalls);
    }

    /** The control: a plain Re-run keeps the round count (the fake records a reset as a step). */
    @Test
    void aPlainRerunKeepsTheRoundCount() {
        assertTrue(service().rerun("TEST-WS", "TEST-REPO", 7L));

        assertFalse(steps.contains("reset"), steps.toString());
    }

    @Test
    void theRoundAndItsRunTokenMoveUnderTheRoundLock() {
        assertTrue(service().rerun("TEST-WS", "TEST-REPO", 7L));

        assertEquals(List.of("lock " + REVIEW_ID, "request", "run token", "unlock", "fetch"), steps);
    }

    /** Step 8b: a re-run of a fork review tells the worker to read the comments for link authors. */
    @Test
    void aRerunOfAnUntrustedReviewIsMarked() {
        untrusted = true;

        assertTrue(service().rerun("TEST-WS", "TEST-REPO", 7L));

        assertTrue(fetches.getFirst().untrustedPullRequest());
    }

    @Test
    void aRerunOfASameRepositoryReviewIsNotMarked() {
        assertTrue(service().rerun("TEST-WS", "TEST-REPO", 7L));

        assertFalse(fetches.getFirst().untrustedPullRequest());
    }

    /** The control: a declined request writes no run token and sends nothing, and still releases the lock. */
    @Test
    void aDeclinedRerunReplacesNoRunToken() {
        starts = false;

        assertFalse(service().rerun("TEST-WS", "TEST-REPO", 7L));

        assertEquals(List.of("lock " + REVIEW_ID, "request", "unlock"), steps);
    }

    /**
     * A merged pull request is refused before anything moves: its admitted run would be cancelled at dispatch and the
     * review left "reviewing" for good (live on spired.dev #468). The dashboard shows the reason.
     */
    @Test
    void aRerunOfAMergedPullRequestIsRefusedBeforeAnythingMoves() {
        prState = "MERGED";

        ClientErrorException refused = assertThrows(ClientErrorException.class,
                () -> service().rerun("TEST-WS", "TEST-REPO", 7L));

        assertEquals(409, refused.getResponse().getStatus());
        String reason = String.valueOf(refused.getResponse().getEntity());
        assertTrue(reason.contains("merged"), reason);
        assertTrue(steps.isEmpty(), "no round is requested: " + steps);
        assertTrue(clearedClaims.isEmpty(), "the worker claims are kept: " + clearedClaims);
    }

    @Test
    void aRerunOfAClosedPullRequestIsRefused() {
        prState = "CLOSED";

        ClientErrorException refused = assertThrows(ClientErrorException.class,
                () -> service().rerun("TEST-WS", "TEST-REPO", 7L));

        String reason = String.valueOf(refused.getResponse().getEntity());
        assertTrue(reason.contains("closed"), reason);
        assertTrue(fetches.isEmpty(), fetches.toString());
    }

    /** A close held the lock while this Re-run waited: no round starts after it, and nothing is deleted. */
    @Test
    void aPullRequestThatEndedWhileTheRerunWaitedStartsNoRound() {
        whileWaiting = () -> prState = "MERGED";

        ClientErrorException refused = assertThrows(ClientErrorException.class,
                () -> service().rerunFull("TEST-WS", "TEST-REPO", 7L));

        assertEquals(409, refused.getResponse().getStatus());
        assertEquals(List.of("lock " + REVIEW_ID), steps, "no reset, no request and no fetch");
        assertTrue(restartCalls.isEmpty(), restartCalls.toString());
        assertTrue(clearedClaims.isEmpty(), "the worker claims are kept: " + clearedClaims);
    }

    private ReviewRerunService service() {
        ReviewRerunService service = new ReviewRerunService();
        service.projection = projection();
        service.rounds = roundLock();
        service.reviewStart = new dev.codespire.orchestrator.review.checks.ReviewStartGate() {
            /** The admission in the round lock: the aggregate's request and, accepted, the run's record (V121). */
            @Override
            public Optional<AcceptedRun> admitHolding(Admission admission) {
                steps.add("request");
                assertEquals(new RecordCommand.RequestReview("TESTSHA1", expectedTrigger, true), admission.request());
                return starts ? Optional.of(new AcceptedRun(2, false)) : Optional.empty();
            }

            @Override
            public void begin(ActionCommand.FetchDiff fetch, AcceptedRun run) {
                steps.add("fetch");
                fetches.add(fetch);
            }
        };
        service.restarts = SagaRepositoryFakes.noRestarts(restartCalls);
        service.roundState = new dev.codespire.orchestrator.readmodel.ReviewRoundState() {
            @Override
            public void resetRounds(String reviewId, String targetBranch) {
                steps.add("reset");
                assertEquals(REVIEW_ID, reviewId);
                assertEquals(null, targetBranch, "a re-run keeps the recorded target branch");
            }
        };
        service.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed-scm");
            }
        };
        service.targets = new dev.codespire.orchestrator.factory.FixTargets() {
            @Override
            public boolean isUntrustedReview(String reviewId) {
                return untrusted;
            }

            @Override
            public Optional<PushTarget> forReview(String reviewId) {
                return Optional.of(new PushTarget("github", "TEST-WS", "TEST-REPO", 7L, "TEST-branch", "main",
                        "TESTSHA1", prState, false));
            }
        };
        return service;
    }

    private ReviewProjection projection() {
        return new TestRepositoryProjection() {
            @Override
            public boolean archived(String reviewId) {
                return false;
            }

            @Override
            public Optional<String> commitOf(String reviewId) {
                return Optional.of("TESTSHA1");
            }

            @Override
            public void clearWorkerIdempotency(String reviewId) {
                clearedClaims.add(reviewId);
            }

            @Override
            public void markRerunStarted(String reviewId, int round) {
                steps.add("run token");
            }
        };
    }

    private ReviewRoundLock roundLock() {
        return new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                whileWaiting.run();
                steps.add("lock " + reviewId);
                T done = work.get();
                steps.add("unlock");
                return done;
            }
        };
    }
}
