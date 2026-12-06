package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.review.ReviewDepth;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    /** The same crash: attempt 2's own copy, after its lease passed, owns the claim again and answers. */
    @Test
    void theNextAttemptRecoversItsOwnLapsedClaim() {
        GenerateAgentReview first = failedFirstAttempt();
        idempotency.claimLeased(SLOT, worker.lease(), 2);
        idempotency.lapseLeases();

        worker.generate(attempt(first, 2));

        assertEquals(2, prompts.size());
        AgentReviewGenerated answered = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(2, answered.attempt());
        assertNull(answered.failure());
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
