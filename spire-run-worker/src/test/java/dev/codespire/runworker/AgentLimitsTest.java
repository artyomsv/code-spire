package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import org.junit.jupiter.api.Test;

/** An operator's limits reach the agent and the check commands of a build (artyomsv/code-spire#634). */
class AgentLimitsTest {

    private final RunUnitBuilderVerifyTest units = new RunUnitBuilderVerifyTest();

    @Test
    void aBuildGetsTheLimitsOfTheDeployment() throws Exception {
        units.builder.limits = limits(8192, 4000);

        RunUnitSpec build = units.builder.builtHeld(units.held(), new CodexAdapter()).unit();

        assertEquals(8L << 30, build.memoryBytes());
        assertEquals(4_000_000_000L, build.nanoCpus());
    }

    /** The checks compile the same code, so they need what the agent needed. */
    @Test
    void theChecksGetTheSameLimits() throws Exception {
        units.successors.limits = limits(8192, 4000);

        VerifyUnitSpec check = units.successors.verifyUnit(units.held(), units.verify(600, "TEST-check"));

        assertEquals(8L << 30, check.memoryBytes());
        assertEquals(4_000_000_000L, check.nanoCpus());
    }

    @Test
    void aLimitNoAgentCanRunInIsRefusedAtStartupByName() {
        assertDoesNotThrow(() -> limits(1024, 500).requireUsable());
        assertRefused("SPIRE_RUN_AGENT_MEMORY_MIB", limits(1023, 500));
        assertRefused("SPIRE_RUN_AGENT_CPU_MILLIS", limits(1024, 499));
        AgentLimits fewThreads = limits(1024, 500);
        fewThreads.maxTasks = 511;
        assertRefused("SPIRE_RUN_AGENT_MAX_TASKS", fewThreads);
    }

    private static void assertRefused(String variable, AgentLimits limits) {
        IllegalStateException refused = assertThrows(IllegalStateException.class, limits::requireUsable);
        assertTrue(refused.getMessage().contains(variable), refused.getMessage());
    }

    private static AgentLimits limits(int memoryMib, int cpuMillis) {
        AgentLimits limits = new AgentLimits();
        limits.memoryMib = memoryMib;
        limits.cpuMillis = cpuMillis;
        return limits;
    }
}
