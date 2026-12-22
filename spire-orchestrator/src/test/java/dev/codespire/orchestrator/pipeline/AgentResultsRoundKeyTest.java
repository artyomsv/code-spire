package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.DefaultLlm;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Separate agents are paid with their round's key: each has a charge of its own, but the key is asked for and named
 * under the round's slot, never the agent's.
 */
class AgentResultsRoundKeyTest extends AgentResultsFixture {

    private static final UUID ROUND_KEY = UUID.fromString("00000000-0000-4000-8000-0000000000c1");

    @Test
    void everyAgentAsksForTheRoundsKey() {
        results.planned(planned(List.of("security", "tests"), true));

        assertEquals(List.of(COMMIT, COMMIT, COMMIT), keySlots);
    }

    @Test
    void theReconcileAndEveryAgentsChargeNameTheRoundsKey() {
        keyUse.record(REVIEW_ID, COMMIT, ROUND_KEY);

        results.planned(new AgentsPlanned(REVIEW_ID, PR, COMMIT, 1, List.of("security"), true, List.of(),
                ModelUsage.of("TEST-model", 10, 5), "TEST-context", new ReviewAgents(1, ReviewDepth.THOROUGH, 4)));
        results.answered(answer("security", 1));
        results.answered(answer(null, 1));

        assertEquals(List.of(CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.RECONCILE),
                CallRefs.of(REVIEW_ID, COMMIT + "@security", ChargeKind.REVIEW),
                CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.REVIEW)), chargedRefs(), "each call keeps its own identity");
        assertEquals(List.of(ROUND_KEY.toString(), ROUND_KEY.toString(), ROUND_KEY.toString()),
                projection.charges.stream().map(ChargeCall::credentialRef).toList());
    }

    /** With no key no agent is sent, so nothing finished and the review fails at once instead of waiting. */
    @Test
    void noUsableKeySendsNoAgentAndEndsTheReview() {
        llm = DefaultLlm.noUsableKey("TEST-provider");

        results.planned(planned(List.of("security", "tests"), false));

        assertTrue(sent.isEmpty(), sent.toString());
        assertEquals(1, failures.size());
        assertTrue(fanOut.rows.isEmpty(), "and the fan-out is closed");
    }
}
