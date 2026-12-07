package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.COMMIT;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REVIEW_ID;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.ROUND;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.answer;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.finish;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.priorA;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.verdict;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review agents, increment 3, Decision 8: the worker finishes one harness agent run's answer. */
class HarnessReviewWorkerAgentsFinishTest {

    private static final HarnessAgentEntry LEAD = HarnessAgentEntry.lead(0);

    private HarnessReviewWorkerFixture fx;

    @BeforeEach
    void setUp() {
        fx = new HarnessReviewWorkerFixture();
    }

    private static String finding(String severity, String agent, String scenario) {
        return "{\"path\":\"src/A.java\",\"line\":3,\"endLine\":3,\"severity\":\"" + severity
                + "\",\"message\":\"TEST-FINDING\",\"suggestion\":null"
                + (scenario == null ? "" : ",\"scenario\":\"" + scenario + "\"")
                + (agent == null ? "" : ",\"agent\":\"" + agent + "\"") + "}";
    }

    private void facts(HarnessAgentEntry entry, Map<String, Boolean> capAgents, boolean judgeOnly) {
        new HarnessAgentClaims(fx.idempotency).remember(new HarnessAgentClaims.Stored(REVIEW_ID, COMMIT, ROUND, entry),
                new HarnessAgentClaims.Facts(capAgents, judgeOnly, List.of()));
    }

    private static FinishHarnessReview run(HarnessAgentEntry entry, String findingJson) {
        return finish(ReviewRunBinding.Kind.REVIEW, answer(findingJson, "")).withEntry(entry);
    }

    private ReviewResult stored(String agent) {
        String key = HarnessAgentClaims.keyOf(agent, ROUND);
        return fx.worker.agentReviews.read(fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(key),
                AgentReviewWorker.aad(REVIEW_ID, COMMIT, key));
    }

    private Finding storedFinding(String agent) {
        return stored(agent).findings().getFirst();
    }

    @Test
    void aSeparateAgentsFindingsAreTaggedInCode() {
        fx.worker.finish(run(HarnessAgentEntry.of("tests", 0), finding("MAJOR", "correctness", "TEST scenario")));

        assertEquals("tests", storedFinding("tests").agent());
    }

    @Test
    void aSeparateRepositoryAgentIsCappedStrictly() {
        HarnessAgentEntry migrations = HarnessAgentEntry.of("migrations", 0);
        facts(migrations, Map.of("migrations", false), false);

        fx.worker.finish(run(migrations, finding("BLOCKER", "security", "TEST scenario")));

        assertEquals(Severity.MINOR, storedFinding("migrations").severity());
        assertEquals("migrations", storedFinding("migrations").agent());
    }

    @Test
    void aSeparateBuiltInIsNotCapped() {
        fx.worker.finish(run(HarnessAgentEntry.of("security", 0), finding("BLOCKER", null, "TEST scenario")));

        assertEquals(Severity.BLOCKER, storedFinding("security").severity());
    }

    @Test
    void theLeadKeepsTheFailClosedCap() {
        facts(LEAD, Map.of("docs", false), false);

        fx.worker.finish(run(LEAD, finding("MAJOR", null, "TEST scenario")));

        assertEquals(Severity.MINOR, storedFinding(null).severity());
    }

    @Test
    void anEntryKeepsUnprovenFindingsForTheMerge() {
        fx.worker.finish(run(HarnessAgentEntry.of("correctness", 0), finding("MAJOR", null, null)));

        assertEquals(1, stored("correctness").findings().size(), "7a runs once, in the merge");
        assertEquals(1, fx.last(AgentReviewGenerated.class).findings());
    }

    @Test
    void theLeadsVerdictsRideTheEvent() throws Exception {
        fx.seedPreparedPrior(false, priorA());

        fx.worker.finish(finish(ReviewRunBinding.Kind.RECONCILE, answer("", verdict(1, "resolved"))).withEntry(LEAD));

        AgentReviewGenerated answered = fx.last(AgentReviewGenerated.class);
        assertEquals(1, answered.verdicts().size(), answered.toString());
        assertNull(answered.agent());
    }

    @Test
    void aJudgeOnlyLeadKeepsNoFindings() {
        facts(LEAD, Map.of(), true);

        fx.worker.finish(run(LEAD, finding("MAJOR", null, "TEST scenario")));

        assertEquals(List.of(), stored(null).findings());
        assertEquals(0, fx.last(AgentReviewGenerated.class).findings());
    }

    @Test
    void anOverCapAnswerFailsTheEntry() {
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, null).withEntry(HarnessAgentEntry.of("tests", 0)));

        AgentReviewGenerated failed = fx.last(AgentReviewGenerated.class);
        assertEquals("its answer was over the size cap", failed.failure());
        assertFalse(failed.retryable());
        assertNull(fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(HarnessAgentClaims.keyOf("tests", ROUND)));
    }

    @Test
    void aRedeliveredEntryFinishReEmitsTheStoredEvent() throws Exception {
        fx.seedPreparedPrior(false, priorA());
        FinishHarnessReview command = finish(ReviewRunBinding.Kind.RECONCILE,
                answer(finding("MAJOR", null, "TEST scenario"), verdict(1, "resolved"))).withEntry(LEAD);

        fx.worker.finish(command);
        AgentReviewGenerated first = fx.last(AgentReviewGenerated.class);
        fx.worker.finish(command);

        assertEquals(2, fx.emitted.size());
        assertEquals(first, fx.last(AgentReviewGenerated.class));
    }

    @Test
    void theStoredAnswerIsEncryptedAndBound() {
        fx.worker.finish(run(HarnessAgentEntry.of("tests", 0), finding("MAJOR", null, "TEST scenario")));

        String key = HarnessAgentClaims.keyOf("tests", ROUND);
        String payload = fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(key);
        assertNotNull(payload);
        assertFalse(payload.contains("TEST-FINDING"), "the stored answer is not plain JSON");
        assertNull(fx.worker.agentReviews.read(payload,
                AgentReviewWorker.aad(REVIEW_ID, COMMIT, HarnessAgentClaims.keyOf("security", ROUND))));
    }

    @Test
    void aHarnessAnswerCarriesNoUsage() {
        fx.worker.finish(run(HarnessAgentEntry.of("tests", 0), finding("MAJOR", null, "TEST scenario")));

        AgentReviewGenerated answered = fx.last(AgentReviewGenerated.class);
        assertNull(answered.usage(), "the run plane charged the run");
        assertNull(answered.failure());
        assertTrue(answered.verdicts().isEmpty());
    }
}
