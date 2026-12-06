package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ReviewDepth;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which agents run separately: one test per cell of Decision 2's table (review agents increment 2). */
class AgentPlanTest {

    private static final List<String> BUILT_INS = AgentPlan.BUILT_IN_ORDER;

    private static ContextItem agent(String name, String run) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md", "---\nkind: agent\nname: " + name
                + "\n" + (run == null ? "" : "run: " + run + "\n") + "---\nTEST check " + name + ".", null);
    }

    @Test
    void economyKeepsAnUnsetAgentCombined() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.ECONOMY, false, List.of(agent("db", null)));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(List.of(), plan.separate());
    }

    @Test
    void economySeparatesARunSeparateAgent() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.ECONOMY, false, List.of(agent("db", "separate")));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of(), plan.combinedRepoAgents());
        assertEquals(List.of("db"), plan.separate());
    }

    @Test
    void economyKeepsARunCombinedAgentCombined() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.ECONOMY, false, List.of(agent("db", "combined")));

        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertFalse(plan.fansOut());
    }

    @Test
    void standardSeparatesAnUnsetAgent() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.STANDARD, false, List.of(agent("db", null)));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of(), plan.combinedRepoAgents());
        assertEquals(List.of("db"), plan.separate());
    }

    @Test
    void standardKeepsARunCombinedAgent() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.STANDARD, false,
                List.of(agent("web", null), agent("db", "combined")));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(List.of("web"), plan.separate());
    }

    @Test
    void thoroughSeparatesEveryBuiltIn() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.THOROUGH, false, List.of(agent("web", null), agent("db", null)));

        assertEquals(List.of(), plan.combinedBuiltIns());
        assertEquals(List.of("security", "correctness", "rules", "tests", "db", "web"), plan.separate());
        assertFalse(plan.hasCombined());
        assertFalse(plan.plans(null), "no combined group to run");
    }

    @Test
    void thoroughKeepsARunCombinedAgentInTheCombinedGroup() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.THOROUGH, false, List.of(agent("db", "combined")));

        assertEquals(List.of(), plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(BUILT_INS, plan.separate());
        assertTrue(plan.hasCombined());
        assertTrue(plan.plans(null));
    }

    @Test
    void economyWithNoAgentDoesNotFanOut() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.ECONOMY, false, List.of());

        assertFalse(plan.fansOut());
        assertTrue(plan.hasCombined());
        assertEquals(List.of(), plan.notes());
    }

    @Test
    void aHarnessNeverFansOut() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.THOROUGH, true, List.of(agent("db", "separate")));

        assertEquals(List.of(), plan.separate());
        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(List.of(AgentPlan.HARNESS_NOTE), plan.notes());
    }

    @Test
    void aHarnessInEconomyWithNoSeparateAgentSaysNothing() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.ECONOMY, true, List.of(agent("db", null)));

        assertEquals(List.of(), plan.notes());
    }

    @Test
    void plansRefusesAnUnknownAgent() {
        AgentPlan plan = AgentPlan.of(ReviewDepth.STANDARD, false, List.of(agent("db", null)));

        assertTrue(plan.plans("db"));
        assertFalse(plan.plans("web"));
        assertFalse(plan.plans("security"), "a combined built-in is not a separate entry");
        assertTrue(plan.plans(null));
    }

    @Test
    void malformedAgentsAreNotPlanned() {
        ContextItem malformed = new ContextItem(ContextItem.AGENT, ".codespire.d/bad.md",
                "---\nkind: agent\nname: bad\nrun: both\n---\nTEST check.", null);

        AgentPlan plan = AgentPlan.of(ReviewDepth.THOROUGH, false, List.of(malformed));

        assertFalse(plan.plans("bad"));
        assertEquals(BUILT_INS, plan.separate());
    }
}
