package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.FailedAgent;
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
 * Separate agents are paid with their round's key, asked for under the round's slot, never the agent's. Each charge
 * names the key its call was sent with. With no key the review ends refused, and a failed call has the key checked.
 */
class AgentResultsRoundKeyTest extends AgentResultsFixture {

    private static final UUID ROUND_KEY = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    private static final UUID NEXT_KEY = UUID.fromString("00000000-0000-4000-8000-0000000000c2");

    @Test
    void everyAgentAsksForTheRoundsKey() {
        results.planned(planned(List.of("security", "tests"), true));

        assertEquals(List.of(COMMIT, COMMIT, COMMIT), keySlots);
    }

    /** Key 1 stops paying while two calls are out, and the round goes on with key 2: key 1 still paid for both. */
    @Test
    void aChargeNamesTheKeyItsCallWasSentWithAfterTheRoundChangedKey() {
        llm = keyed(ROUND_KEY);
        results.planned(planned(List.of("security"), true));
        keyUse.record(REVIEW_ID, COMMIT, NEXT_KEY);

        results.answered(answer("security", 1));
        results.answered(answer(null, 1));

        assertEquals(List.of(ROUND_KEY.toString(), ROUND_KEY.toString()), chargedKeys());
    }

    @Test
    void aRetriedCallIsChargedToTheKeyOfItsSecondSend() {
        llm = keyed(ROUND_KEY);
        results.planned(planned(List.of("security"), false));
        results.answered(failed("security", 1, true));
        llm = keyed(NEXT_KEY);
        results.dispatchDue(key(), NOW.plusSeconds(AgentResults.RETRY_DELAY_SECONDS));

        results.answered(answer("security", 2));

        assertEquals(List.of(NEXT_KEY.toString()), chargedKeys());
    }

    /** A call in flight at the upgrade has no key of its own recorded, so its charge falls back to the round's. */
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
                chargedKeys());
    }

    /** With no key no agent is sent: nothing was paid for, and the review ends at once with the reason. */
    @Test
    void noUsableKeySendsNoAgentAndEndsTheReviewRefused() {
        llm = DefaultLlm.noUsableKey("TEST-provider");

        results.planned(planned(List.of("security", "tests"), false));

        assertTrue(sent.isEmpty(), sent.toString());
        assertRefused();
    }

    @Test
    void aSpentKeyBudgetEndsTheReviewRefusedWithTheDate() {
        llm = DefaultLlm.keyBudgetReached("TEST-provider", java.time.Instant.parse("2027-01-01T00:00:00Z"));

        results.planned(planned(List.of("security", "tests"), false));

        assertTrue(sent.isEmpty(), sent.toString());
        assertRefused();
        assertTrue(projection.notes.getLast().contains("2027-01-01 00:00 UTC"), projection.notes.toString());
    }

    /** The key can pay again by the time the review ends: it is refused all the same, and the note names the provider. */
    @Test
    void aKeyThatComesBackDoesNotHideWhyTheAgentsWereNotSent() {
        llm = DefaultLlm.noUsableKey("TEST-provider");
        results.planned(planned(List.of("security"), true));
        projection.statuses.clear();
        projection.notes.clear();
        llm = keyed(NEXT_KEY);

        new AgentEndings(new AgentEndings.Sinks(results.saga, results.workerLlmCredentials)).end(key(),
                List.of(new FailedAgent("security", AgentFailureReasons.REFUSED_KEY)));

        assertRefused();
    }

    private void assertRefused() {
        assertEquals(List.of("refused"), projection.statuses);
        assertTrue(projection.notes.getLast().contains("TEST-provider"), projection.notes.toString());
        assertTrue(recorded.contains(new RecordCommand.RecordFailure(COMMIT, "agents", false)),
                "the aggregate leaves REVIEWING: " + recorded);
        assertTrue(failures.isEmpty(), "refused, not failed: " + failures);
        assertTrue(fanOut.rows.isEmpty(), "and the fan-out is closed");
    }

    /** One agent answered before the key stopped paying: its work is paid for, so it is merged and posted. */
    @Test
    void anAnswerPaidForIsMergedAlthoughAnotherAgentHadNoKey() {
        results.planned(planned(List.of("security", "tests"), false));
        results.answered(failed("tests", 1, true));
        llm = DefaultLlm.noUsableKey("TEST-provider");
        results.dispatchDue(key(), NOW.plusSeconds(AgentResults.RETRY_DELAY_SECONDS));

        results.answered(answer("security", 1));

        assertEquals(1, merges().size());
        assertEquals(List.of(new FailedAgent("tests", AgentFailureReasons.REFUSED_KEY)), merges().getFirst().failed());
        assertTrue(projection.statuses.isEmpty(), projection.statuses.toString());
    }

    // ---- a failed call has the round's key checked ------------------------------

    @Test
    void agentsThatAllFailedHaveTheKeyCheckedOnce() {
        results.planned(planned(List.of("security", "tests"), false));

        results.answered(failed("security", 1, false));
        results.answered(failed("tests", 1, false));

        assertEquals(List.of(REVIEW_ID + "|" + COMMIT), keyFeedback.asked);
        assertEquals(1, failures.size(), "and the review fails as before");
    }

    @Test
    void aFailedAgentHasTheKeyCheckedAlthoughAnotherAnswered() {
        results.planned(planned(List.of("security", "tests"), false));

        results.answered(answer("security", 1));
        results.answered(failed("tests", 1, false));

        assertEquals(List.of(REVIEW_ID + "|" + COMMIT), keyFeedback.asked);
        assertEquals(1, merges().size());
    }

    /** No call was made for a refused agent, so there is nothing to learn about the key. */
    @Test
    void anAgentThatWasNeverSentChecksNoKey() {
        allowedCalls = 1; // the second decision refuses

        results.planned(planned(List.of("security", "tests"), false));
        results.answered(answer("security", 1));

        assertEquals(1, merges().size());
        assertTrue(keyFeedback.asked.isEmpty(), keyFeedback.asked.toString());
    }

    private static DefaultLlm keyed(UUID key) {
        return DefaultLlm.spendable("TEST-packed-llm", "TEST-model").paidBy("TEST-provider", key);
    }

    private List<String> chargedKeys() {
        return projection.charges.stream().map(ChargeCall::credentialRef).toList();
    }
}
