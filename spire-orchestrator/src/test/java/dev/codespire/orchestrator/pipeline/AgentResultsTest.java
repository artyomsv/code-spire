package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeKind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The orchestrator holds a review while its separate agents answer (review agents 2b, Task 5): one dispatch per entry,
 * each behind the spend gate; each answer charged under its own ref, outside the stale-run guard; a retryable failure
 * sent once more; and the merge sent only when every entry settled.
 */
class AgentResultsTest extends AgentResultsFixture {

    @Test
    void eachAgentIsChargedUnderItsOwnRef() {
        results.planned(planned(List.of("security", "migrations"), true));

        results.answered(answer("security", 1));
        results.answered(answer("migrations", 1));
        results.answered(answer(null, 1));

        assertEquals(List.of(CallRefs.of(REVIEW_ID, COMMIT + "@security", ChargeKind.REVIEW),
                CallRefs.of(REVIEW_ID, COMMIT + "@migrations", ChargeKind.REVIEW),
                CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.REVIEW)), chargedRefs());
    }

    @Test
    void theCombinedGroupKeepsTheEconomyRef() {
        results.planned(planned(List.of("migrations"), true));

        results.answered(answer(null, 1));

        assertEquals(List.of(CallRefs.of(REVIEW_ID, CallRefs.reviewSlot(COMMIT, 1), ChargeKind.REVIEW)), chargedRefs());
    }

    @Test
    void theReconcileIsChargedOnceFromThePlan() {
        AgentsPlanned planned = new AgentsPlanned(REVIEW_ID, PR, COMMIT, 1, List.of("security"), false, List.of(),
                ModelUsage.of("TEST-model", 10, 5), "TEST-context", new ReviewAgents(1, ReviewDepth.THOROUGH, 4));

        results.planned(planned);
        results.planned(planned); // a redelivery: the ledger's ON CONFLICT keeps one line per ref

        assertEquals(CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.RECONCILE), chargedRefs().getFirst());
        assertTrue(chargedRefs().stream().allMatch(ref -> ref.endsWith("|RECONCILE")), "no review call was charged");
    }

    @Test
    void aStaleAnswerIsChargedNotApplied() {
        results.planned(planned(List.of("security"), false));
        run = 2; // a Re-run on the same head started since

        results.answered(answer("security", 1));

        assertEquals(1, chargedRefs().size(), "the paid call is charged whatever happened since");
        assertEquals("OUTSTANDING", fanOut.rows.get(key()).calls.get("security").state, "and never applied");
        assertTrue(merges().isEmpty());
    }

    @Test
    void aRefusedDispatchFailsThatAgentOnly() {
        allowedCalls = 1; // the second decision refuses

        results.planned(planned(List.of("security", "tests"), false));

        assertEquals(List.of("security"), sent.stream().map(GenerateAgentReview::agent).toList());
        assertTrue(fanOut.rows.get(key()).calls.get("tests").failure.startsWith("refused: "));
        assertEquals("OUTSTANDING", fanOut.rows.get(key()).calls.get("security").state);
    }

    @Test
    void aRedeliveredPlanSendsNothingTwice() {
        AgentsPlanned planned = planned(List.of("security", "tests"), true);

        results.planned(planned);
        results.planned(planned);

        assertEquals(3, sent.size(), "each entry is sent once: the second plan finds every entry marked dispatched");
        GenerateAgentReview combined = sent.stream().filter(c -> c.agent() == null).findFirst().orElseThrow();
        assertEquals(1, combined.attempt());
        assertEquals(NOW.plusSeconds(3600), combined.notAfter(), "the command carries the deadline as its notAfter");
        assertEquals("TEST-context", combined.contextRef());
    }

    @Test
    void aRetryableFailureIsSentAgainOnceThenFails() {
        results.planned(planned(List.of("security"), false));

        results.answered(failed("security", 1, true));
        results.dispatchDue(key(), NOW.plusSeconds(AgentResults.RETRY_DELAY_SECONDS));
        results.answered(failed("security", 2, true));

        assertEquals(List.of(1, 2), sent.stream().map(GenerateAgentReview::attempt).toList());
        assertEquals(1, failures.size(), "the second failure counts, and with nothing finished the review fails");
        assertTrue(fanOut.rows.isEmpty(), "the failed review's row is closed");
        assertEquals("security: the call failed twice", failures.getFirst().error());
        assertEquals(List.of(FailureOutlook.CAN_GO_AWAY), outlooks, "a transient fault twice: worth a later restart");
    }

    /** One agent whose call fails for good is enough to keep the review waiting for a person. */
    @Test
    void onlyAllTransientReasonsMayRestartTheReview() {
        results.planned(planned(List.of("security", "tests"), false));
        results.answered(failed("tests", 1, false));
        results.answered(failed("security", 1, true));
        results.dispatchDue(key(), NOW.plusSeconds(AgentResults.RETRY_DELAY_SECONDS));
        results.answered(failed("security", 2, true));

        assertEquals(1, failures.size());
        assertEquals(List.of(FailureOutlook.STAYS), outlooks);
    }

    @Test
    void aRefusedCapOrModelNeverRestartsAndNoNamedAgentIsNotAReason() {
        for (String refused : List.of(AgentFailureReasons.REFUSED_CAP, AgentFailureReasons.REFUSED_MODEL,
                AgentFailureReasons.REFUSED_KEY, AgentFailureReasons.REFUSED_ACCOUNT, AgentFailureReasons.CALL_FAILED)) {
            assertEquals(FailureOutlook.STAYS, AgentFailureReasons.outlook(List.of(new FailedAgent("tests", refused))));
        }
        for (String transientReason : List.of(AgentFailureReasons.EXPIRED, AgentFailureReasons.OUTCOME_UNKNOWN,
                AgentResults.DEADLINE_FAILURE)) {
            assertEquals(FailureOutlook.CAN_GO_AWAY,
                    AgentFailureReasons.outlook(List.of(new FailedAgent("tests", transientReason))));
        }
        assertEquals(FailureOutlook.STAYS, AgentFailureReasons.outlook(List.of()));
    }

    @Test
    void theLastAnswerSendsMerge() {
        results.planned(planned(List.of("security", "migrations"), true));

        results.answered(answer("security", 1));
        results.answered(failed("migrations", 1, false));
        results.answered(answer(null, 1));

        MergeFindings merge = merges().getFirst();
        assertEquals(List.of("", "security"), merge.answered());
        assertEquals(List.of(new FailedAgent("migrations", "the call failed")), merge.failed());
        assertEquals(1, merges().size());
        assertTrue(failures.isEmpty());
    }

    /** The lead's reconcile is stored under this round's claims, so the merge must look there (artyomsv/code-spire#783). */
    @Test
    void theMergeNamesItsClaimRound() {
        results.lifecycle = ClaimRoundFakes.startedAfresh(results.lifecycle);
        results.planned(planned(List.of("security"), false));

        results.answered(answer("security", 1));

        assertEquals(ClaimRoundFakes.CLAIM_ROUND, merges().getFirst().claimRound());
    }

    /** Review of PR #531: the merge carries the review's round, so the worker filters it as the round requires. */
    @Test
    void theMergeCarriesTheReviewRound() {
        round = new dev.codespire.contract.review.ReviewRound(4, 3, dev.codespire.contract.review.ReviewRound.NEVER);
        results.planned(planned(List.of("security"), false));

        results.answered(answer("security", 1));

        assertEquals(round, merges().getFirst().reviewRound());
    }

    /** Round-aware re-review, slice 2: each agent call carries the round, so the worker reads the delta from round 2. */
    @Test
    void eachAgentCallCarriesTheReviewRound() {
        round = new dev.codespire.contract.review.ReviewRound(2, 3, dev.codespire.contract.review.ReviewRound.NEVER);

        results.planned(planned(List.of("security", "tests"), true));

        assertEquals(3, sent.size());
        assertTrue(sent.stream().allMatch(c -> round.equals(c.reviewRound())), sent.toString());
    }

    /** Review of PR #502, M-1: no reason the orchestrator stores or sends carries text it does not know. */
    @Test
    void anUnknownReasonIsStoredAsItsCategory() {
        results.planned(planned(List.of("security", "tests"), false));

        results.answered(failed("security", 1, false));
        results.answered(answer("tests", 1));

        assertEquals("the call failed", fanOut.rows.get(key()).calls.get("security").failure);
        assertTrue(merges().getFirst().failed().stream().noneMatch(f -> f.reason().contains("TEST-SECRET")));
    }

    @Test
    void aRefusalNamesItsRuleNotItsFigures() {
        allowedCalls = 0;

        results.planned(planned(List.of("security"), false));

        assertEquals("security: " + AgentFailureReasons.REFUSED_CAP, failures.getFirst().error());
    }

    @Test
    void anEarlyMergeIsNotSent() {
        results.planned(planned(List.of("security", "tests"), false));

        results.answered(answer("security", 1));

        assertTrue(merges().isEmpty(), "tests is still outstanding");
    }

    @Test
    void aFailedCombinedCallIsNamedAsTheCombinedCall() {
        results.planned(planned(List.of("security"), true));

        results.answered(answer("security", 1));
        results.answered(failed(null, 1, false));

        assertEquals(FailedAgent.COMBINED, merges().getFirst().failed().getFirst().agent());
        assertNull(sent.stream().filter(c -> !"security".equals(c.agent())).findFirst().orElseThrow().agent());
    }
}
