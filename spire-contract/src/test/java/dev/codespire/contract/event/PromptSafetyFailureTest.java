package dev.codespire.contract.event;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptSafetyFailureTest {

    @Test
    void aSafetyRefusalKeepsTheRetryAndSpendRulesOfAnAgentFailure() {
        RunFailureCause refused = RunFailureCause.of("PROMPT_SAFETY_REFUSED");
        assertEquals(RunFailureCause.PROMPT_SAFETY_REFUSED, refused);
        assertEquals("The vendor's safety filter rejected the review prompt", refused.title());
        assertEquals(RunFailureCause.AGENT_FAILED, RunFailureCause.of("HARNESS_EXIT_NONZERO"));
        for (RunFailureCause cause : List.of(refused, RunFailureCause.AGENT_FAILED)) {
            assertFalse(cause.isRetryable());
            assertTrue(cause.agentMayHaveSpent());
        }
    }
}
