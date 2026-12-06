package dev.codespire.worker.adapters;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The agent lane holds a record for a thread and its own call before it acks it (review agents 2b, PR #502). */
class AgentLaneBudgetTest {

    @Test
    void refusesAThresholdBelowOneCall() {
        long oneCall = AgentLaneBudget.needed(600);

        String refusal = AgentLaneBudget.refusalFor(600, (int) oneCall);

        assertNotNull(refusal, "a threshold equal to one call leaves no headroom");
        assertTrue(refusal.contains("agent-reviews-in"), refusal);
        assertTrue(refusal.contains("SPIRE_KAFKA_ACK_MAX_AGE_MS"), refusal);
    }

    /** Review of PR #502, H-1 round 4: a record is acknowledged after its own call, so it waits for two. */
    @Test
    void aRecordWaitsForAThreadAndItsOwnCall() {
        assertTrue(AgentLaneBudget.needed(600) >= 2 * 600_000L, "a call to free a thread, then its own call");
        assertNotNull(AgentLaneBudget.refusalFor(600, (int) (2 * 600_000L)), "no room for the fetches and the store");
    }

    @Test
    void theDefaultsPass() {
        assertNull(AgentLaneBudget.refusalFor(600, 1_800_000), "600 s and 30 minutes, the shipped defaults");
    }

    @Test
    void aZeroThresholdIsRefused() {
        assertNotNull(AgentLaneBudget.refusalFor(600, 0));
    }
}
