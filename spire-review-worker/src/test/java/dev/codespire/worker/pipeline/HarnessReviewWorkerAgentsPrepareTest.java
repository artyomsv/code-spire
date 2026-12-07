package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewFailed;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.llm.HarnessEntryInputs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.COMMIT;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REPO;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REVIEW_ID;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.ROUND;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.file;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.prior;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.priorA;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review agents, increment 3: the worker plans a harness review's separate runs and prepares each entry. */
class HarnessReviewWorkerAgentsPrepareTest {

    private HarnessReviewWorkerFixture fx;

    @BeforeEach
    void setUp() {
        fx = new HarnessReviewWorkerFixture();
    }

    private static ContextItem agent(String name, String header) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md",
                "---\nkind: agent\nname: " + name + "\n" + header + "---\nTEST check " + name + ".", null);
    }

    private static PrepareHarnessReview prepare(String ref, PriorRun prior, ReviewAgents agents) {
        ReviewRunBinding.Kind kind = prior == null ? ReviewRunBinding.Kind.REVIEW : ReviewRunBinding.Kind.RECONCILE;
        return new PrepareHarnessReview(REVIEW_ID, REPO, 7, COMMIT, ref, null, prior, ROUND, kind, null, agents, null);
    }

    private static ReviewAgents separate(ReviewDepth depth) {
        return new ReviewAgents(ROUND, depth, 4).withSeparateRuns();
    }

    @Test
    void economyPreparesTodaysSingleRun() throws Exception {
        String ref = fx.contextRef(new ContextItem(ContextItem.RULE, ".codespire", "- TEST main rule", null));
        HarnessReviewWorkerFixture today = new HarnessReviewWorkerFixture();
        String todayRef = today.contextRef(new ContextItem(ContextItem.RULE, ".codespire", "- TEST main rule", null));

        fx.worker.prepare(prepare(ref, null, separate(ReviewDepth.ECONOMY)));
        today.worker.prepare(HarnessReviewWorkerFixture.prepareReview(todayRef));

        assertEquals(List.of(today.last(HarnessReviewPrepared.class)), fx.emitted);
        assertNull(fx.last(HarnessReviewPrepared.class).entry());
    }

    @Test
    void anOlderOrchestratorNeverFansOut() throws Exception {
        String ref = fx.contextRef(agent("db", ""));

        fx.worker.prepare(prepare(ref, null, new ReviewAgents(ROUND, ReviewDepth.THOROUGH, 4)));

        assertEquals(1, fx.emitted.size(), fx.emitted.toString());
        assertTrue(fx.emitted.get(0) instanceof HarnessReviewPrepared, fx.emitted.toString());
    }

    @Test
    void thoroughPlansAndPreparesNothing() throws Exception {
        String ref = fx.contextRef(agent("db", ""));

        fx.worker.prepare(prepare(ref, null, separate(ReviewDepth.THOROUGH)));

        AgentsPlanned planned = fx.last(AgentsPlanned.class);
        assertEquals(1, fx.emitted.size(), fx.emitted.toString());
        assertTrue(planned.harness());
        assertEquals(List.of("security", "correctness", "rules", "tests", "db"), planned.separate());
        assertFalse(planned.combined(), "a first review with no combined group has no lead");
        assertEquals(ROUND, planned.run());
        assertEquals(ref, planned.contextRef());
        assertTrue(fx.idempotency.slots.isEmpty(), "the planning prepare writes no claim: " + fx.idempotency.slots);
    }

    @Test
    void aReReviewPlansALeadEvenWhenEveryAgentIsSeparate() throws Exception {
        String ref = fx.contextRef(List.of());

        fx.worker.prepare(prepare(ref, prior(priorA()), separate(ReviewDepth.THOROUGH)));

        assertTrue(fx.last(AgentsPlanned.class).combined());
    }

    @Test
    void anEntryPrepareEchoesItsEntryWithPaths() throws Exception {
        String ref = fx.contextRef(List.of(agent("migrations", "paths: [\"db/**\"]\n"), agent("api", "")));

        fx.worker.prepare(prepare(ref, null, separate(ReviewDepth.STANDARD)).withEntry(
                HarnessAgentEntry.of("migrations", 1)));

        HarnessReviewPrepared prepared = fx.last(HarnessReviewPrepared.class);
        assertEquals(new HarnessAgentEntry("migrations", 1, List.of("db/**")), prepared.entry());
        assertNotNull(file(prepared.inputs(), "agents-migrations.md"));
        assertNull(file(prepared.inputs(), "agents-api.md"));
        assertEquals(List.of("agents-migrations.md"), prepared.inputs().agentFiles());
    }

    @Test
    void aSeparateEntryOfAReReviewListsTheReportedFindings() throws Exception {
        String ref = fx.contextRef(List.of());
        PrepareHarnessReview command = new PrepareHarnessReview(REVIEW_ID, REPO, 7, COMMIT, ref, null,
                prior(priorA()), ROUND, ReviewRunBinding.Kind.REVIEW, null, separate(ReviewDepth.THOROUGH),
                HarnessAgentEntry.of("tests", 1));

        fx.worker.prepare(command);

        HarnessReviewPrepared prepared = fx.last(HarnessReviewPrepared.class);
        assertNotNull(file(prepared.inputs(), HarnessReviewInputs.REPORTED_FINDINGS));
        assertNull(file(prepared.inputs(), HarnessReviewInputs.PRIOR_FINDINGS));
        assertEquals(0, fx.compareFetches, "a separate agent numbers nothing, so it compares nothing");
    }

    @Test
    void anUnplannedEntryFailsWithItsEntry() throws Exception {
        String ref = fx.contextRef(List.of());

        fx.worker.prepare(prepare(ref, null, separate(ReviewDepth.STANDARD)).withEntry(
                HarnessAgentEntry.of("security", 1)));

        HarnessReviewFailed failed = fx.last(HarnessReviewFailed.class);
        assertEquals(HarnessEntryInputs.NOT_PLANNED, failed.error());
        assertFalse(failed.retryable());
        assertEquals(HarnessAgentEntry.of("security", 1), failed.entry());
    }

    @Test
    void aTransientEntryFailureIsRetryable() throws Exception {
        String ref = fx.contextRef(List.of());
        fx.prFailure = new UncheckedIOException(new IOException("TEST-transient"));

        fx.worker.prepare(prepare(ref, null, separate(ReviewDepth.THOROUGH)).withEntry(
                HarnessAgentEntry.of("security", 2)));

        HarnessReviewFailed failed = fx.last(HarnessReviewFailed.class);
        assertTrue(failed.retryable());
        assertEquals(2, failed.entry().attempt());
    }

    @Test
    void theEntrysCapAgentsAreRemembered() throws Exception {
        String ref = fx.contextRef(List.of(agent("migrations", "blocking: true\n")));
        HarnessAgentEntry entry = HarnessAgentEntry.of("migrations", 1);

        fx.worker.prepare(prepare(ref, null, separate(ReviewDepth.STANDARD)).withEntry(entry));

        assertEquals(java.util.Map.of("migrations", true), new HarnessAgentClaims(fx.idempotency).read(
                new HarnessAgentClaims.Stored(REVIEW_ID, COMMIT, ROUND, entry)).capAgents());
    }
}
