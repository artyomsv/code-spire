package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lead {@code GenerateReview} plans separate agents (review agents, increment 2b, Task 3): when nothing runs alone
 * it is today's review, byte for byte; otherwise it reconciles once, announces the plan and makes no review call.
 */
class ReviewWorkerAgentsTest extends ReviewWorkerInputLimitFixture {

    private List<ContextItem> context = List.of();

    private void withContext(List<ContextItem> items) {
        context = items;
        worker.contextReader = new AssembledContextReader() {
            @Override
            public List<ContextItem> load(String contextRef, int maxRepoAgents) {
                return context;
            }
        };
    }

    private static ContextItem agent(String name, String run) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md", "---\nkind: agent\nname: " + name
                + "\n" + (run == null ? "" : "run: " + run + "\n") + "---\nTEST check " + name + ".", null);
    }

    /** A command from an orchestrator that holds separate runs (review of PR #502, H-3). */
    private static GenerateReview at(GenerateReview command, ReviewDepth depth) {
        return command.withAgents(new ReviewAgents(1, depth, 4).withSeparateRuns());
    }

    /** An orchestrator from before separate runs: it could not hold a fan-out, so nothing may fan out. */
    @Test
    void anOrchestratorWithoutSeparateRunsGetsOneCall() {
        withContext(List.of(agent("migrations", "separate")));

        worker.generateReview(firstReview().withAgents(new ReviewAgents(1, ReviewDepth.THOROUGH, 4)));

        assertEquals(1, llmCalls.size(), "today's one call, with the agent combined");
        assertInstanceOf(ReviewGenerated.class, emitted.getLast());
        assertTrue(emitted.stream().noneMatch(AgentsPlanned.class::isInstance), "an older orchestrator would drop it");
    }

    @Test
    void theCapabilityLetsARunSeparateFileFanOut() {
        withContext(List.of(agent("migrations", "separate")));

        worker.generateReview(at(firstReview(), ReviewDepth.ECONOMY));

        assertEquals(List.of("migrations"), assertInstanceOf(AgentsPlanned.class, emitted.getLast()).separate());
    }

    @Test
    void economyIsTodaysPath() {
        worker.generateReview(at(firstReview(), ReviewDepth.ECONOMY));

        assertEquals(1, llmCalls.size(), "one review call");
        assertTrue(idempotency.postedFor(REVIEW_ID, COMMIT).containsKey(ReviewWorker.LLM_KEY), "the LLM claim, as today");
        assertInstanceOf(ReviewGenerated.class, emitted.getLast());
        assertTrue(emitted.stream().noneMatch(AgentsPlanned.class::isInstance), "nothing fans out");
    }

    @Test
    void aRunSeparateFileFansOutEvenInEconomy() {
        withContext(List.of(agent("migrations", "separate"), agent("docs", null)));

        worker.generateReview(at(firstReview(), ReviewDepth.ECONOMY));

        AgentsPlanned planned = assertInstanceOf(AgentsPlanned.class, emitted.getLast());
        assertEquals(List.of("migrations"), planned.separate());
        assertTrue(planned.combined(), "the built-ins and docs stay in the combined call");
        assertEquals(0, llmCalls.size(), "the lead makes no review call");
        assertFalse(idempotency.postedFor(REVIEW_ID, COMMIT).containsKey(ReviewWorker.LLM_KEY));
    }

    @Test
    void thoroughPlansEveryBuiltInAndNoCall() {
        worker.generateReview(at(firstReview(), ReviewDepth.THOROUGH));

        AgentsPlanned planned = assertInstanceOf(AgentsPlanned.class, emitted.getLast());
        assertEquals(List.of("security", "correctness", "rules", "tests"), planned.separate());
        assertFalse(planned.combined());
        assertEquals(1, planned.run());
        assertEquals(0, llmCalls.size());
    }

    @Test
    void aReReviewReconcilesOnceBeforePlanning() {
        GenerateReview command = at(followUp(priorAtDemo5()), ReviewDepth.THOROUGH);

        worker.generateReview(command);
        AgentsPlanned first = assertInstanceOf(AgentsPlanned.class, emitted.getLast());
        worker.generateReview(command);
        AgentsPlanned again = assertInstanceOf(AgentsPlanned.class, emitted.getLast());

        assertEquals(1, llmCalls.size(), "one reconcile call, never a second, and no review call");
        assertEquals(1, first.verdicts().size(), "the prior finding's verdict rides on the plan");
        assertNotNull(first.reconcileUsage(), "the reconcile is charged from the plan");
        assertEquals(first, again, "a redelivered lead emits an equal event");
    }

    /** As on Economy's path: a redelivered lead takes the persisted reconcile, never a fresh compare fetch. */
    @Test
    void aRedeliveredLeadNeverRefetchesTheCompareDiff() {
        GenerateReview command = at(followUp(priorAtDemo5()), ReviewDepth.THOROUGH);
        worker.generateReview(command);
        int fetches = compareFetches;
        AgentsPlanned first = assertInstanceOf(AgentsPlanned.class, emitted.getLast());
        compareDiff = null; // if refetched, this would be read as "no incremental diff"

        worker.generateReview(command);

        assertEquals(fetches, compareFetches, "the redelivery fetches no compare diff");
        assertEquals(first, assertInstanceOf(AgentsPlanned.class, emitted.getLast()));
    }
}
