package dev.codespire.harness.claudecode;

import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.harness.HarnessInvocation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The thinking level on Claude Code's command line, and the levels the orchestrator may offer for it. */
class ClaudeCodeAdapterEffortTest {

    private final ClaudeCodeAdapter adapter = new ClaudeCodeAdapter();

    @Test
    void aThinkingLevelIsPassedAsTheEffortFlag() {
        for (String level : List.of("low", "medium", "high", "xhigh", "max")) {
            String script = adapter.command(atEffort(level)).get(2);

            assertTrue(script.endsWith(" --model '" + ClaudeCodeInvocations.MODEL + "' --effort " + level), script);
            assertTrue(script.contains(" " + String.join(" ", ClaudeCodeAdapter.GUARDED_FLAGS) + " "), script);
        }
    }

    /** The CLI only warns about a level it does not know and runs at its default, so the arm must refuse it. */
    @Test
    void aThinkingLevelTheCliDoesNotKnowIsRefused() {
        HarnessInvocation unknown = atEffort("testlevel");

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> adapter.command(unknown));
        assertEquals("effort_not_offered", refused.getMessage());
    }

    private static HarnessInvocation atEffort(String level) {
        return new HarnessInvocation("run_TEST", "TEST-review", "/workspace", ClaudeCodeInvocations.MODEL, Map.of(),
                Duration.ofMinutes(30), level)
                .proxied().withProjectGuidance(HarnessInvocation.ProjectGuidance.IGNORED);
    }

    /**
     * The orchestrator never sees this adapter: it offers the levels {@link HarnessPolicy} says the adapter takes. A
     * level only one of the two knows would be hidden, or saved and then refused when the review runs.
     */
    @Test
    void theContractOffersExactlyTheLevelsThisArmPasses() {
        assertEquals(Set.of("low", "medium", "high", "xhigh", "max"), ClaudeCodeAdapter.EFFORTS);
        assertEquals(ClaudeCodeAdapter.EFFORTS, HarnessPolicy.effortsOf("claude_code"));
    }
}
