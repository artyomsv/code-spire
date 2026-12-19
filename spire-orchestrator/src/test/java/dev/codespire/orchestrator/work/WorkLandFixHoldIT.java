package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemLifecycle;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A land fix that stops is handed on the head it started from; the build it left unpushed is told to end. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandFixHoldIT extends WorkLandFixture {
    private static final String FIXED = "f".repeat(40);
    private static final String HOLDS_OF_RUN = "SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?";

    /** A fix that reached its checkpoint and waits there. @return its command */
    private RunCommand.ExecuteWorkRun fixAtItsCheckpoint() throws Exception {
        openAt(HEAD, "unstable", "failure");
        land.drain();
        dispatcher.drain();
        RunCommand.ExecuteWorkRun fix = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        assertEquals(0, count(HOLDS_OF_RUN, fix.runId()), "a fix that is being verified keeps its build");
        return fix;
    }

    @Test
    void aFixWhoseVerifyIsStoppedHoldsItsUnpushedBuild() throws Exception {
        String id = approved();
        RunCommand.ExecuteWorkRun fix = fixAtItsCheckpoint();
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        WorkGate gate = store.load(id).gate();

        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-stop-" + UUID.randomUUID(), false, null,
                "TEST-land-admin").status());

        assertEquals(1, count(HOLDS_OF_RUN, fix.runId()));
    }

    /** A fix also stops on a status from which an item outside a fix could go on; the hand-off itself tells then. */
    @Test
    void aHandedFixHoldsItsBuildWhateverStoppedIt() throws Exception {
        String id = approved();
        RunCommand.ExecuteWorkRun fix = fixAtItsCheckpoint();

        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection connection = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(connection, id);
                store.appendDecision(connection, store.history(id),
                        WorkItemLifecycle.landHanded(store.load(id), "land_fix_stopped"), "TEST-hand:" + UUID.randomUUID());
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });

        assertEquals("awaiting_input", store.load(id).workflowStatus());
        assertEquals(1, count(HOLDS_OF_RUN, fix.runId()));
    }
}
