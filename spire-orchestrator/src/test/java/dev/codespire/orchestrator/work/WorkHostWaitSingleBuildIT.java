package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.HostReports.HOST_A;
import static dev.codespire.orchestrator.work.HostReports.HOST_B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.work.WorkGate;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

/** The retry of a build that is no plan step: another part of the assembly chooses its start and writes its prompt. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkHostWaitSingleBuildIT extends WorkBuildStoreCase {

    @Inject WorkHostWait hostWait;
    @Inject WorkStarts starts;
    @Inject FactoryQueueView view;
    @Inject RunWorkerStatusConsumer statuses;

    private void pass() {
        starts.fill();
        hostWait.pass(view.find());
    }

    @Test
    void aRetryStartsFromTheBaseWithTheNote() throws Exception {
        RunCommand.ExecuteWorkRun build = dispatch(55);
        String id = itemOf(build);
        ready(build, HeldIn.disk(null).at(HOST_A));
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        WorkGate gate = store.load(id).gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry", true, "TEST retry", "TEST-delivery-admin").status());
        executeWith("DELETE FROM run_worker");
        new HostReports(statuses, factorySlots).takesBuilds(HOST_B);
        pass();
        executeWith("UPDATE work_run_effect SET waits_for_host_since=waits_for_host_since-interval '2 hours' WHERE work_item_id=?", id);

        pass();
        dispatcher.drain();

        assertNotEquals(build.runId(), heldCommands.getLast().runId(), "the retry was sent");
        assertNull(heldCommands.getLast().execution().startFromRunId());
        assertTrue(heldCommands.getLast().execution().prompt()
                .contains("Its commits could not be read, so this build starts again from the base."));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", build.runId()));
    }
}
