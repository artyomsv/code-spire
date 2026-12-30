package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Which kind each waiting row of a generated item is, and the gate of a specification. The kinds of a land fix and of
 * a review fix are asserted where those tests dispatch one.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class FactoryQueueKindsIT extends WorkStepsFixture {

    @Inject FactoryQueueView view;
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;

    @Test
    void resumedStepWaitsForCapacityAndClaimsOnce() throws Exception {
        String id = building("autonomous", 95, 2);
        dev.codespire.contract.command.RunCommand.ExecuteWorkRun parked = last();
        FactoryTurn turn = resumeSecondStep(id);
        assertEquals(List.of(Kind.CONTINUATION), queueKinds());
        workerWithSlots(0);
        assertThrows(NoFreeSlot.class, () -> builds.dispatch(turn));
        assertEquals(2, heldCommands.size());
        // The revoked build may still occupy a worker slot.
        workerWithSlots(2);
        assertTrue(builds.dispatch(turn));
        assertFalse(builds.dispatch(turn));
        assertEquals(3, heldCommands.size());
        assertEquals(parked.runId(), last().execution().startFromRunId());
        assertEquals(3, store.load(id).progress().runs());
    }

    private FactoryTurn resumeSecondStep(String id) throws Exception {
        passStep(id, "1".repeat(40), "TEST-first");
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(),
                preview.binding(), "TEST-retry");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        return EffectDrain.turn(store.load(id).progress().attemptId());
    }

    @Test
    void resumedStepReadsThePreparedHeadOnlyAfterTicketRecovery() throws Exception {
        int ticket = 97;
        String id = building("autonomous", ticket, 2);
        String checkpoint = last().runId();
        FactoryTurn turn = resumeSecondStep(id);
        workerWithSlots(2);
        long admittedRuns = store.load(id).progress().runs();
        assertEquals(3, admittedRuns, "resume admission counts the third run before dispatch");
        int priorCommands = heldCommands.size();

        Instant start = Instant.now();
        class TestClock extends WorkClock {
            Instant time = start;

            @Override public Instant now() { return time; }
        }
        TestClock clock = new TestClock();
        QuarkusMock.installMockForType(clock, WorkClock.class);
        forge.resetRequests();
        var outage = forge.stubFor(get(urlEqualTo(issuePath(ticket))).willReturn(aResponse().withStatus(503)));
        var ticketRequest = getRequestedFor(urlEqualTo(issuePath(ticket)));

        assertWaitingWithoutForgeReads(id, turn, admittedRuns, priorCommands);
        int reads = forge.findAll(ticketRequest).size();
        assertTrue(reads > 0, "the resumed attempt must try to read its ticket");

        clock.time = start.plus(WorkUnreadTicket.PAUSE.dividedBy(2));
        assertWaitingWithoutForgeReads(id, turn, admittedRuns, priorCommands);
        forge.verify(reads, ticketRequest);

        forge.removeStub(outage);
        clock.time = start.plus(WorkUnreadTicket.PAUSE);
        assertTrue(builds.dispatch(turn));
        assertTrue(forge.findAll(ticketRequest).size() > reads, "the due retry must read the ticket again");
        forge.verify(1, getRequestedFor(urlPathEqualTo("/repos/" + scope + "/branches/main")));
        assertEquals(admittedRuns, store.load(id).progress().runs());
        assertEquals(priorCommands + 1, heldCommands.size());
        assertEquals(turn.attemptId(), last().work().buildAttemptId());
        assertEquals(checkpoint, last().execution().startFromRunId());
    }

    private void assertWaitingWithoutForgeReads(String id, FactoryTurn turn, long admittedRuns, int priorCommands) throws Exception {
        assertFalse(builds.dispatch(turn));
        var item = store.load(id);
        assertEquals("active", item.workflowStatus(), item.reason());
        assertEquals(turn.attemptId(), item.progress().attemptId());
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE attempt_id=? AND state='pending'", turn.attemptId()));
        assertEquals(admittedRuns, item.progress().runs());
        assertEquals(priorCommands, heldCommands.size());
        forge.verify(0, getRequestedFor(urlPathEqualTo("/repos/" + scope + "/branches/main")));
        forge.verify(0, getRequestedFor(urlPathMatching("/repos/" + scope + "/pulls(/.*)?")));
    }

    /** The build of an item is in {@link FactoryQueueViewIT}. */
    @Test
    void theItemOfADraftAndOfACheckHasAPlace() throws Exception {
        String id = started("autonomous", 94);
        workerWithSlots(0);
        assertEquals(List.of(Kind.DRAFT), queueKinds());
        assertTrue(view.find().shown().places().containsKey(id), "a draft");

        executeWith("DELETE FROM run_worker");
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(1)));
        dispatcher.drain();
        saga.on(ready(last(), "1".repeat(40), "TEST-decision"));
        workerWithSlots(0);
        assertEquals(List.of(Kind.CHECK), queueKinds());
        assertTrue(view.find().shown().places().containsKey(id), "a check");
    }

    @Test
    void aFirstStepIsAFirstBuildAndTheLaterOnesAndARetryContinueTheItem() throws Exception {
        String id = started("autonomous", 91);
        assertEquals(List.of(Kind.DRAFT), queueKinds());
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        assertEquals(List.of(Kind.DRAFT), queueKinds(), "a plan is a draft too");
        saga.on(artifact(dispatched(), plan(2)));
        assertEquals(List.of(Kind.FIRST_BUILD), queueKinds());
        dispatcher.drain();

        saga.on(ready(last(), "1".repeat(40), "TEST-decision"));
        assertEquals(List.of(Kind.CHECK), queueKinds());
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        assertEquals(List.of(Kind.CONTINUATION), queueKinds(), "the second step");
        dispatcher.drain();

        failVerify(id, "2".repeat(40), "TEST-decision");
        assertEquals(200, retry(id).status());
        assertEquals(List.of(Kind.CONTINUATION), queueKinds(), "a retry");
    }

    @Test
    void aSpecificationWaitsForASlotAndWritesNothingAboutIt() throws Exception {
        String id = started("autonomous", 92);
        UUID attempt = store.load(id).progress().attemptId();
        workerWithSlots(0);

        assertThrows(NoFreeSlot.class, () -> drafts.dispatch(EffectDrain.turn(attempt)));

        assertEquals("pending", effectState(attempt));
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE attempt_id=? AND reason IS NULL AND deferrals=0", attempt));
        workerWithSlots(1);
        assertTrue(drafts.dispatch(EffectDrain.turn(attempt)));
        assertEquals(1, slotsInUse());
    }

    @Test
    void aSpecificationGoesToTheWorkerThatItsRowNames() throws Exception {
        String id = started("autonomous", 95);
        workerWithSlots(1);
        executeWith("UPDATE run_worker SET partitions='{4}'");

        assertTrue(drafts.dispatch(EffectDrain.turn(store.load(id).progress().attemptId())));

        assertEquals(new RunTarget("TEST-run-worker", 4), targets.get(draftRuns.getLast().runId()));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_to='TEST-run-worker' AND dispatched_partition=4",
                draftRuns.getLast().runId()));
    }

    @Test
    void aSpecificationAsksForThePartitionsAfterItsReadsAndBeforeItsClaim() throws Exception {
        UUID attempt = store.load(started("autonomous", 96)).progress().attemptId();
        List<String> questions = new ArrayList<>();
        QuarkusMock.installMockForType(TestTopics.asked(() -> questions.add(momentOfTheQuestion(96)), new KnownPartitions(PARTITIONS)), WorkTopic.class);
        forge.resetRequests();

        assertTrue(drafts.dispatch(turnOfAPass(attempt)));

        assertEquals(List.of("after the ticket, outside the claim"), questions);
    }

    /** A rate limit ends by itself: it waits for the reset and is not one of the failed reads that stop an item. */
    @Test
    void aRateLimitedSpecificationWaitsForTheResetWithABound() throws Exception {
        String id = started("autonomous", 94);
        UUID attempt = store.load(id).progress().attemptId();
        forge.stubFor(get(urlEqualTo(issuePath(94))).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));

        for (int waits = 1; waits <= WorkRateWait.MAX_WAITS; waits++) {
            assertFalse(drafts.dispatch(EffectDrain.turn(attempt)));
            assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE attempt_id=? AND waits=? AND deferrals=0 AND state='pending'"
                    + " AND reason='tracker_rate_limited' AND retry_after BETWEEN now()+interval '9 minutes' AND now()+interval '11 minutes'", attempt, waits));
        }
        assertEquals("active", store.load(id).workflowStatus());

        assertFalse(drafts.dispatch(EffectDrain.turn(attempt)));

        assertState(store.load(id), "spec", "stopped", "tracker_rate_limit_persisted");
        assertEquals("refused", effectState(attempt));
    }

    /** A draft that reaches its claim after a failed read is deferred, before the claim asks for a slot. */
    @Test
    void aDeferredSpecificationIsNotInTheOrderUntilItsTime() throws Exception {
        String id = started("autonomous", 93);
        UUID attempt = store.load(id).progress().attemptId();
        workerWithSlots(0);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main")).willReturn(aResponse().withStatus(503)));

        assertFalse(drafts.dispatch(EffectDrain.turn(attempt)));

        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE attempt_id=? AND deferrals=1 AND retry_after>now()", attempt));
        assertEquals(List.of(), queueKinds());
        executeWith("UPDATE work_prepare_effect SET retry_after=now()-interval '1 second' WHERE attempt_id=?", attempt);
        assertEquals(List.of(Kind.DRAFT), queueKinds());
    }
}
