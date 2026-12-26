package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.orchestrator.factory.RunCommandEmitter;
import dev.codespire.orchestrator.factory.RunResultSaga;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * An item that is over tells the run worker, so the build that waits at its checkpoint is ended and its workspace can
 * be released. Before, only a takeover, a retired item, a merge and a close did; a Stop at a gate left the build
 * ready until its ticket was closed.
 */
@QuarkusTest
@TestSecurity(user = "TEST-over-admin", roles = "spire-admin")
class WorkItemOverIT extends WorkPreparedFixture {
    private static final String HOLDS_OF_RUN = "SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?";
    private static final String HOLDS_OF_ITEM = "SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?";
    private static final String TWO_HOURS_AGO =
            "UPDATE work_run_hold_outbox SET created_at=now()-interval '2 hours' WHERE run_id=?";

    @Inject RunResultSaga saga;
    @Inject WorkRunHolds holds;
    @Inject WorkItemControl control;
    @Inject WorkLimitStopExpiry limitStops;
    final List<RunCommand.HoldWorkRun> sent = new ArrayList<>();

    /** The fixture's emitter keeps a dispatch; this one keeps what the hold drain sends too. */
    @BeforeEach
    void keepControlCommands() {
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override
            public void dispatch(RunCommand command, RunTarget target) {
                RunCommand.ExecuteWorkRun held = assertInstanceOf(RunCommand.ExecuteWorkRun.class, command);
                heldCommands.add(held);
                dispatched.add(held.execution());
            }

            @Override
            public void control(RunCommand command) {
                sent.add(assertInstanceOf(RunCommand.HoldWorkRun.class, command));
            }
        }, RunCommandEmitter.class);
    }

    /** A build at its checkpoint whose verify failed: the item waits at the verify gate. @return the item */
    private String waitingAtTheVerifyGate(int number) throws Exception {
        return waitingAtTheVerifyGate("autonomous", number);
    }

    private String waitingAtTheVerifyGate(String profile, int number) throws Exception {
        String id = admit(profile, number);
        register(id);
        buildsAndFailsVerify(id, "b".repeat(40));
        return id;
    }

    private void buildsAndFailsVerify(String id, String head) {
        dispatcher.drain();
        RunCommand.ExecuteWorkRun build = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), head, List.of("TEST-file"),
                Map.of("INPUT", 7L), 9));
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        assertEquals("waiting_approval", store.load(id).workflowStatus());
    }

    private void retryBuild(String id) {
        WorkGate gate = store.load(id).gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry-" + gate.id(), true, null,
                "TEST-over-admin").status());
    }

    /** Both runs of the item failed verify, and the retry after them met the run limit. @return the item */
    private String stoppedAtTheRunLimit(int number) throws Exception {
        String id = waitingAtTheVerifyGate("autonomous-two-runs", number);
        retryBuild(id);
        buildsAndFailsVerify(id, "c".repeat(40));
        retryBuild(id);
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("policy_cap_reached", store.load(id).reason());
        return id;
    }

    private void sweepAt(Instant now) {
        QuarkusMock.installMockForType(new WorkClock() {
            @Override
            public Instant now() {
                return now;
            }
        }, WorkClock.class);
        limitStops.sweep();
    }

    private void stop(String id) {
        WorkGate gate = store.load(id).gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-stop-" + id, false, null,
                "TEST-over-admin").status());
        assertEquals("stopped", store.load(id).workflowStatus());
    }

    private String runOf() {
        return heldCommands.getLast().runId();
    }

    /** How often the drain sent this test's run its hold; the database may hold the rows of other tests. */
    private long sentToThisRun() {
        return sentTo(runOf());
    }

    private long sentTo(String runId) {
        return sent.stream().filter(hold -> hold.runId().equals(runId)).count();
    }

    /** The hold was sent once, and then its window passed. */
    private void sentOnceAndPastItsWindow() throws Exception {
        holds.drain();
        assertEquals(1, sentToThisRun());
        executeWith(TWO_HOURS_AGO, runOf());
    }

    /** The tracker answers this issue with no label: the item is no longer selected. */
    private void labelRemoved(int number) {
        ObjectNode ticket = mapper.createObjectNode().put("id", 50000 + number).put("number", number)
                .put("repository_url", forge.baseUrl() + "/repos/" + scope)
                .put("html_url", forge.baseUrl() + "/" + scope + "/issues/" + number)
                .put("title", "TEST-prepared-task").put("body", "TEST-identical task").put("state", "open");
        ticket.putArray("labels");
        forge.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(
                com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo("/repos/" + scope + "/issues/" + number))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.okJson(ticket.toString())));
    }

    @Test
    void anItemThatWaitsForItsAnswerKeepsItsBuild() throws Exception {
        waitingAtTheVerifyGate(131);

        assertEquals(0, count(HOLDS_OF_RUN, runOf()), "Retry build starts from the build that waits");
    }

    @Test
    void aStopAtTheVerifyGateHoldsTheBuildThatWaits() throws Exception {
        String id = waitingAtTheVerifyGate(132);

        stop(id);

        assertEquals(1, count(HOLDS_OF_RUN + " AND work_item_id=?", runOf(), id));
        holds.drain();
        assertEquals(1, sentToThisRun());
    }

    /** The build that frees a workspace here is the earlier one: it still waits at its checkpoint. */
    @Test
    void aRetryThatFailsHoldsTheBuildItStartedFrom() throws Exception {
        String id = waitingAtTheVerifyGate(133);
        String first = runOf();
        WorkGate gate = store.load(id).gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry-" + id, true, null,
                "TEST-over-admin").status());
        dispatcher.drain();
        assertNotEquals(first, runOf(), "the retry is a run of its own");
        assertEquals(0, count(HOLDS_OF_RUN, first), "a retry that runs still needs the build it started from");

        saga.on(new RunResult.RunFailed(runOf(), "AGENT_FAILED", "TEST-agent failure", false, Map.of("INPUT", 1L),
                List.of()));

        assertEquals("failed", store.load(id).workflowStatus());
        holds.drain();
        assertEquals(1, sentTo(first));
    }

    /** Its verify result came after the item lost its label: nothing will ever use the build that waits. */
    @Test
    void anItemThatIsNoLongerSelectedHoldsItsBuild() throws Exception {
        String id = admit("autonomous", 136);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun build = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"),
                Map.of("INPUT", 7L), 9));
        verifier.drain();
        labelRemoved(136);

        verifyResults.apply(failed(verifies.getLast()));

        assertEquals("not_eligible", store.load(id).workflowStatus());
        assertEquals(1, count(HOLDS_OF_RUN, runOf()));
    }

    /** The run worker retired this build by itself, so no result will ever end it: the hold is not sent for ever. */
    @Test
    void aHoldForABuildThatWaitsIsSentForItsWindowOnly() throws Exception {
        stop(waitingAtTheVerifyGate(134));
        sentOnceAndPastItsWindow();

        holds.drain();

        assertEquals(1, sentToThisRun(), "an hour is the window");
    }

    /** The orchestrator or the broker was down for longer than the window: the hold is not dropped unsent. */
    @Test
    void aHoldThatWasNeverSentIsSentHoweverOldItIs() throws Exception {
        stop(waitingAtTheVerifyGate(137));
        executeWith(TWO_HOURS_AGO, runOf());

        holds.drain();

        assertEquals(1, sentToThisRun());
    }

    /** The way out for a build whose hold was missed: closing its ticket sends the hold again. */
    @Test
    void aClosedTicketStartsTheWindowAgain() throws Exception {
        String id = waitingAtTheVerifyGate(138);
        stop(id);
        sentOnceAndPastItsWindow();

        control.retire(id, "TEST-close-" + id, "TEST ticket closed");
        holds.drain();

        assertEquals(2, sentToThisRun());
    }

    /** A build that still runs has compute to stop: its hold is repeated until its result ends it. */
    @Test
    void aHoldForABuildThatRunsIsSentWithNoLimit() throws Exception {
        stop(waitingAtTheVerifyGate(135));
        sentOnceAndPastItsWindow();
        executeWith("UPDATE factory_run SET status='running' WHERE run_id=?", runOf());

        holds.drain();

        assertEquals(2, sentToThisRun());
    }

    /** An admin may raise its limits, and it goes on from the build that waits. */
    @Test
    void aStopAtALimitKeepsItsBuilds() throws Exception {
        String id = stoppedAtTheRunLimit(139);

        assertEquals(0, count(HOLDS_OF_ITEM, id));
    }

    /** The profile's approval lifetime is an hour, counted from the stop: a policy saved later moves nothing. */
    @Test
    void aStopAtALimitEndsItsBuildsAfterTheApprovalLifetime() throws Exception {
        String id = stoppedAtTheRunLimit(140);
        Instant stoppedAt = store.history(id).getLast().occurredAt();
        saveCeiling("autonomous");
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        assertEquals(stoppedAt.plusSeconds(3600), WorkLimitStopExpiry.keptUntil(store.history(id)));

        sweepAt(stoppedAt.plus(Duration.ofMinutes(59)));
        assertEquals(0, count(HOLDS_OF_ITEM, id));

        sweepAt(stoppedAt.plus(Duration.ofMinutes(61)));
        assertEquals(2, count(HOLDS_OF_ITEM, id), "one for each run");
        limitStops.sweep();
        assertEquals(2, count(HOLDS_OF_ITEM, id));
    }

    /** The new generation meets the same limit, and only the readmit itself says that the older builds are of no use. */
    @Test
    void aReadmitEndsTheBuildsOfTheOlderGeneration() throws Exception {
        String id = stoppedAtTheRunLimit(141);

        assertEquals(200, transitions.resume(id, store.history(id).size(), true).status());

        assertEquals("policy_cap_reached", store.load(id).reason());
        assertEquals(2, count(HOLDS_OF_ITEM + " AND generation=1", id));
    }
}
