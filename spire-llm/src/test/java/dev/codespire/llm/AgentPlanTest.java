package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewRunBinding;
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
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.ECONOMY, List.of(agent("db", null)));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(List.of(), plan.separate());
    }

    @Test
    void economySeparatesARunSeparateAgent() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.ECONOMY, List.of(agent("db", "separate")));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of(), plan.combinedRepoAgents());
        assertEquals(List.of("db"), plan.separate());
    }

    @Test
    void economyKeepsARunCombinedAgentCombined() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.ECONOMY, List.of(agent("db", "combined")));

        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertFalse(plan.fansOut());
    }

    @Test
    void standardSeparatesAnUnsetAgent() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.STANDARD, List.of(agent("db", null)));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of(), plan.combinedRepoAgents());
        assertEquals(List.of("db"), plan.separate());
    }

    @Test
    void standardKeepsARunCombinedAgent() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.STANDARD,
                List.of(agent("web", null), agent("db", "combined")));

        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(List.of("web"), plan.separate());
    }

    @Test
    void thoroughSeparatesEveryBuiltIn() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.THOROUGH, List.of(agent("web", null), agent("db", null)));

        assertEquals(List.of(), plan.combinedBuiltIns());
        assertEquals(List.of("security", "correctness", "rules", "tests", "db", "web"), plan.separate());
        assertFalse(plan.hasCombined());
        assertFalse(plan.plans(null), "no combined group to run");
    }

    @Test
    void thoroughKeepsARunCombinedAgentInTheCombinedGroup() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.THOROUGH, List.of(agent("db", "combined")));

        assertEquals(List.of(), plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(BUILT_INS, plan.separate());
        assertTrue(plan.hasCombined());
        assertTrue(plan.plans(null));
    }

    @Test
    void economyWithNoAgentDoesNotFanOut() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.ECONOMY, List.of());

        assertFalse(plan.fansOut());
        assertTrue(plan.hasCombined());
        assertEquals(List.of(), plan.notes());
    }

    @Test
    void aHarnessWithoutSeparateRunsKeepsOneRun() {
        AgentPlan plan = AgentPlan.forHarness(new ReviewAgents(1, ReviewDepth.THOROUGH, 4),
                List.of(agent("db", "separate")));

        assertEquals(List.of(), plan.separate());
        assertEquals(BUILT_INS, plan.combinedBuiltIns());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(List.of(AgentPlan.HARNESS_NOTE), plan.notes());
    }

    @Test
    void aHarnessWithSeparateRunsFollowsTheApiTable() {
        AgentPlan plan = AgentPlan.forHarness(new ReviewAgents(1, ReviewDepth.THOROUGH, 4).withSeparateRuns(),
                List.of(agent("db", "combined")));

        assertEquals(BUILT_INS, plan.separate());
        assertEquals(List.of("db"), plan.combinedRepoAgents());
        assertEquals(List.of(), plan.notes());
    }

    @Test
    void anOlderOrchestratorsHarnessReviewNeverFansOut() {
        AgentPlan plan = AgentPlan.forHarness(null, List.of(agent("db", null)));

        assertFalse(plan.fansOut());
        assertEquals(List.of(), plan.notes());
    }

    @Test
    void aHarnessInEconomyWithNoSeparateAgentSaysNothing() {
        AgentPlan plan = AgentPlan.forHarness(new ReviewAgents(1, ReviewDepth.ECONOMY, 4), List.of(agent("db", null)));

        assertEquals(List.of(), plan.notes());
    }

    @Test
    void theLeadExistsForAReReviewEvenWhenEveryAgentIsSeparate() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.THOROUGH, List.of());

        assertFalse(plan.hasLead(ReviewRunBinding.Kind.REVIEW));
        assertTrue(plan.hasLead(ReviewRunBinding.Kind.RECONCILE));
    }

    @Test
    void entriesPutTheLeadFirst() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.STANDARD, List.of(agent("web", null), agent("db", null)));

        assertEquals(List.of("", "db", "web"), plan.harnessEntries(ReviewRunBinding.Kind.REVIEW));
        assertEquals(BUILT_INS, AgentPlan.forApi(ReviewDepth.THOROUGH, List.of())
                .harnessEntries(ReviewRunBinding.Kind.REVIEW));
    }

    @Test
    void plansRefusesAnUnknownAgent() {
        AgentPlan plan = AgentPlan.forApi(ReviewDepth.STANDARD, List.of(agent("db", null)));

        assertTrue(plan.plans("db"));
        assertFalse(plan.plans("web"));
        assertFalse(plan.plans("security"), "a combined built-in is not a separate entry");
        assertTrue(plan.plans(null));
    }

    @Test
    void malformedAgentsAreNotPlanned() {
        ContextItem malformed = new ContextItem(ContextItem.AGENT, ".codespire.d/bad.md",
                "---\nkind: agent\nname: bad\nrun: both\n---\nTEST check.", null);

        AgentPlan plan = AgentPlan.forApi(ReviewDepth.THOROUGH, List.of(malformed));

        assertFalse(plan.plans("bad"));
        assertEquals(BUILT_INS, plan.separate());
    }
}
