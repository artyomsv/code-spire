package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.review.ReviewDepth;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The claim records the attempt that owns it (review of PR #502, mole and beaver round 4): after the next attempt took
 * a failed attempt's claim over, a late copy of the older attempt never takes it back or calls the model, even once the
 * newer attempt's worker died and its lease passed, and the older attempt's delayed cleanup never ends the newer claim.
 */
class AgentReviewWorkerAttemptTest extends AgentReviewWorkerFixture {

    private static final CommentIdempotencyStore.Slot SLOT = new CommentIdempotencyStore.Slot(REVIEW_ID, COMMIT,
            "LLM:agent:security#1");

    /** Beaver's trace: 1 fails at 100 s; 2 takes over at 150 s and dies; a copy of 1 arrives at 1,051 s. */
    @Test
    void aLateCopyOfAFailedAttemptNeverCallsAfterTheNextTookOver() {
        GenerateAgentReview first = failedFirstAttempt();
        idempotency.claimLeased(SLOT, worker.lease(), 2); // attempt 2 starts its call, then its worker dies
        idempotency.lapseLeases();

        worker.generate(first);

        assertEquals(1, prompts.size(), "attempt 1 paid once and never again");
        assertEquals(1, emitted.size(), "nor did it announce anything: the claim is attempt 2's");
        assertEquals(Integer.valueOf(2), idempotency.attempts.get(REVIEW_ID + "|" + COMMIT + "|LLM:agent:security#1"));
    }

    /**
     * Beaver's same-attempt trace: attempt 2's request reaches the provider, then its process dies (no cleanup runs);
     * its copy after the lease passed makes no third request: it settles attempt 2 as "the call's outcome is unknown",
     * not retryable, kept on the claim, so a later copy replays that failure.
     */
    @Test
    void aCopyOfACrashedAttemptSettlesItAndNeverCallsAgain() {
        GenerateAgentReview second = attempt(failedFirstAttempt(), 2);
        duringCall = () -> {
            idempotency.dead = true; // the process is killed: nothing after this line runs
            throw new ProcessKilled();
        };
        assertThrows(ProcessKilled.class, () -> worker.generate(second));
        idempotency.dead = false;
        idempotency.lapseLeases();

        worker.generate(second);
        worker.generate(second);

        assertEquals(2, prompts.size(), "one request per authorized attempt, never a third");
        AgentReviewGenerated settled = assertInstanceOf(AgentReviewGenerated.class, emitted.get(1));
        assertEquals(2, settled.attempt());
        assertEquals(AgentClaims.OUTCOME_UNKNOWN, settled.failure());
        assertFalse(settled.retryable(), "the orchestrator authorizes no further paid attempt for it");
        assertEquals(settled, emitted.getLast(), "the later copy replays the kept failure");
        assertEquals(3, emitted.size());
    }

    /**
     * Beaver's H-4 (review of PR #502): attempt 2's worker is slow, not dead. Its lease passes, a copy settles the claim
     * as an unknown outcome, then the original finishes: its late answer neither overwrites the settled failure nor is
     * announced as a second outcome.
     */
    @Test
    void aSlowAttemptsLateAnswerNeverOverwritesItsSettledClaim() {
        GenerateAgentReview second = attempt(failedFirstAttempt(), 2);
        duringCall = () -> {
            idempotency.lapseLeases();
            worker.generate(second); // a copy after the lease settles attempt 2
        };

        worker.generate(second);

        assertEquals(2, prompts.size(), "the copy paid for nothing");
        assertEquals(2, emitted.size(), "attempt 1's failure and the settled outcome; the late answer is not announced");
        AgentReviewGenerated settled = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(AgentClaims.OUTCOME_UNKNOWN, settled.failure());
        assertEquals(AgentClaims.encode(AgentClaims.unknownOutcome(2)), idempotency.outcome(SLOT, 2),
                "the settled failure stays on the claim");
    }

    /** A process death the test can throw past the worker's own catch of RuntimeException. */
    private static final class ProcessKilled extends Error {
    }

    /** Beaver's interleaving: attempt 1's cleanup, delayed past attempt 2's takeover, leaves attempt 2's live claim. */
    @Test
    void anOlderAttemptsDelayedCleanupKeepsTheNewerClaim() {
        GenerateAgentReview first = failedFirstAttempt();
        idempotency.claimLeased(SLOT, worker.lease(), 2); // attempt 2 is calling

        idempotency.release(SLOT, 1); // attempt 1's cleanup, resumed late
        worker.generate(attempt(first, 2)); // a copy of attempt 2 while it calls

        assertEquals(1, prompts.size(), "attempt 2's claim was kept, so its copy paid for nothing");
        assertEquals(1, emitted.size());
    }

    /** Attempt 1, failed and announced: its failure is kept on the claim. */
    private GenerateAgentReview failedFirstAttempt() {
        GenerateAgentReview first = command("security", ReviewDepth.THOROUGH, 1);
        callFailure = new IllegalStateException("TEST provider down");
        worker.generate(first);
        callFailure = null;
        return first;
    }
}
