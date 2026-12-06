package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.review.ReviewDepth;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A paid answer whose store fails is not a failed call (review of PR #502, mole; issue #503): the store is tried again,
 * a write that committed before its connection failed is kept, never overwritten, and a store that cannot finish keeps
 * the paid claim and leaves the record unacknowledged, never announcing a retryable failure or paying again.
 */
class AgentReviewWorkerStoreTest extends AgentReviewWorkerFixture {

    private static final String CLAIM = REVIEW_ID + "|" + COMMIT + "|LLM:agent:security#1";

    @Test
    void aStoreThatFailsOnceIsTriedAgainAndTheAnswerAnnounced() {
        idempotency.storeFailures = 1;

        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        assertOneAnswerAnnounced();
    }

    @Test
    void aStoreThatCommittedBeforeItsConnectionFailedIsKeptNotOverwritten() {
        idempotency.storeFailures = 1;
        idempotency.commitsBeforeFailing = true;

        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        assertOneAnswerAnnounced();
    }

    /** Every try fails after the first committed: the record is nacked, and its redelivery replays the kept answer. */
    @Test
    void aCommittedStoreIsAnnouncedByTheRedelivery() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        idempotency.storeFailures = AgentOutcomes.STORE_TRIES;
        idempotency.commitsBeforeFailing = true;
        assertThrows(AgentOutcomes.NotKept.class, () -> worker.generate(command));
        assertTrue(emitted.isEmpty(), "no retryable failure replaced the paid answer");

        worker.generate(command);

        assertOneAnswerAnnounced();
    }

    /** Nothing could be stored: the paid claim is kept, a copy makes no call, and after the lease it is settled. */
    @Test
    void aStoreThatCannotFinishKeepsThePaidClaim() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        idempotency.storeFailures = AgentOutcomes.STORE_TRIES;

        assertThrows(AgentOutcomes.NotKept.class, () -> worker.generate(command));
        assertTrue(idempotency.slots.containsKey(CLAIM), "the claim is not released for another paid call");
        assertNull(idempotency.slots.get(CLAIM));
        worker.generate(command); // a redelivery while the lease runs
        assertTrue(emitted.isEmpty(), "no failure was announced and the copy was held");
        idempotency.lapseLeases();
        worker.generate(command);

        assertEquals(1, prompts.size(), "the paid call was never repeated");
        AgentReviewGenerated settled = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(AgentClaims.OUTCOME_UNKNOWN, settled.failure());
        assertFalse(settled.retryable());
    }

    /** One paid call, its answer stored once and announced once with its usage; no failure on the way. */
    private void assertOneAnswerAnnounced() {
        assertEquals(1, prompts.size(), "no second paid call");
        assertEquals(1, emitted.size());
        AgentReviewGenerated answered = assertInstanceOf(AgentReviewGenerated.class, emitted.getFirst());
        assertNull(answered.failure());
        assertNotNull(answered.usage(), "the usage is announced, so the call is charged");
        assertEquals(1, storedAnswer("security", 1).findings().size(), "the answer is the one stored");
    }
}
