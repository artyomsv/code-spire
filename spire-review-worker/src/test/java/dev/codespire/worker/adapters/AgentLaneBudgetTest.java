package dev.codespire.worker.adapters;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The agent lane holds a record for at most one call before its claim acks it (review agents, increment 2b). */
class AgentLaneBudgetTest {

    @Test
    void refusesAThresholdBelowOneCall() {
        long oneCall = AgentLaneBudget.needed(600);

        String refusal = AgentLaneBudget.refusalFor(600, (int) oneCall);

        assertNotNull(refusal, "a threshold equal to one call leaves no headroom");
        assertTrue(refusal.contains("agent-reviews-in"), refusal);
        assertTrue(refusal.contains("SPIRE_KAFKA_ACK_MAX_AGE_MS"), refusal);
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
