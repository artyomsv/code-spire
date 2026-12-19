package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.orchestrator.factory.RunCommandEmitter;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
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

    @Inject RunResultSaga saga;
    @Inject WorkRunHolds holds;
    final List<RunCommand.HoldWorkRun> sent = new ArrayList<>();

    /** The fixture's emitter keeps a dispatch; this one keeps what the hold drain sends too. */
    @BeforeEach
    void keepControlCommands() {
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override
            public void dispatch(RunCommand command) {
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
        String id = admit("autonomous", number);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun build = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"),
                Map.of("INPUT", 7L), 9));
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        return id;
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
        return sent.stream().filter(hold -> hold.runId().equals(runOf())).count();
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

    @Test
    void aBuildThatFailsForGoodIsHeld() throws Exception {
        String id = admit("autonomous", 133);
        register(id);
        dispatcher.drain();

        saga.on(new RunResult.RunFailed(runOf(), "AGENT_FAILED", "TEST-agent failure", false, Map.of("INPUT", 1L),
                List.of()));

        assertEquals("failed", store.load(id).workflowStatus());
        assertEquals(1, count(HOLDS_OF_RUN, runOf()));
    }

    /** The run worker retired this build by itself, so no result will ever end it: the hold is not sent for ever. */
    @Test
    void aHoldForABuildThatWaitsIsSentForItsWindowOnly() throws Exception {
        stop(waitingAtTheVerifyGate(134));
        executeWith("UPDATE work_run_hold_outbox SET created_at=now()-interval '2 hours' WHERE run_id=?", runOf());

        holds.drain();

        assertEquals(0, sentToThisRun(), "an hour is the window");
    }

    /** A build that still runs has compute to stop: its hold is repeated until its result ends it. */
    @Test
    void aHoldForABuildThatRunsIsSentWithNoLimit() throws Exception {
        stop(waitingAtTheVerifyGate(135));
        executeWith("UPDATE work_run_hold_outbox SET created_at=now()-interval '2 hours' WHERE run_id=?", runOf());
        executeWith("UPDATE factory_run SET status='running' WHERE run_id=?", runOf());

        holds.drain();

        assertEquals(1, sentToThisRun());
    }
}
