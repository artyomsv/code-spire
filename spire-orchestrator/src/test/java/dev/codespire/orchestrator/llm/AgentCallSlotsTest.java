package dev.codespire.orchestrator.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Each agent's call is its own slot, so its own charge; the combined group keeps Economy's (review agents 2b). */
class AgentCallSlotsTest {

    @Test
    void combinedIsTheBareSlot() {
        assertEquals(CallRefs.reviewSlot("abc", 1), AgentCallSlots.of("abc", 1, null));
        assertEquals("abc#run2", AgentCallSlots.of("abc", 2, ""));
    }

    @Test
    void anAgentOnRun2() {
        assertEquals("abc#run2@security", AgentCallSlots.of("abc", 2, "security"));
        assertEquals("abc@migrations", AgentCallSlots.of("abc", 1, "migrations"));
    }
}
