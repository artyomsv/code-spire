package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-stop-admin", roles = "spire-admin")
class WorkDispatchStopIT extends WorkStopFixture {
    @Test void unconsumedBuildClaimIsRecoveredOnce() throws Exception {
        String id = admit("autonomous", 86);
        register(id);
        interruptFirstClaim(WorkDispatch.Kind.BUILD);
        assertThrows(IllegalStateException.class, dispatcher::drain);
        dispatcher.drain();
        dispatcher.drain();
        assertEquals(1, heldCommands.size());
    }

    @Test void unconsumedVerificationIsRecoveredOnce() throws Exception {
        verifying();
        interruptFirstClaim(WorkDispatch.Kind.VERIFY);
        assertThrows(IllegalStateException.class, verifier::drain);
        verifier.drain();
        verifier.drain();
        assertEquals(1, verifies.size());
    }

    @Test
    void pendingBuildIsRefusedWithoutCreatingAHoldForAnUnboundRun() throws Exception {
        String id = admit("autonomous", 83);
        register(id);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='pending'", id));
        stop(id).statusCode(200);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='refused'", id));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
    }

    @Test
    void intakeWithoutAnAttemptCannotBeRestartedByPreparation() throws Exception {
        String id = admit("autonomous", 85);
        stop(id).statusCode(200);
        var outcome = transitions.prepare(id, store.history(id).size(), preparation("TEST-admin"));
        assertEquals("explicit_readmission_required", outcome.reason());
        dispatcher.drain();
        assertTrue(heldCommands.isEmpty());
    }

    @Test
    void stopBetweenBuildClaimAndSendSurvivesRecoveryAndTakeover() throws Exception {
        String id = admit("autonomous", 86);
        register(id);
        stopBeforeSend(control, WorkDispatch.Kind.BUILD);
        dispatcher.drain();
        var item = store.load(id);
        assertEquals("stopped", item.workflowStatus());
        control.suspend(id, "tracker", "TEST-late", "900123", null);
        dispatcher.dispatch(item.progress().attemptId());
        dispatcher.drain();
        assertEquals(item, store.load(id));
        assertTrue(heldCommands.isEmpty());
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='refused'", id));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE work_item_id=? AND status='cancelled'", id));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
    }

    @Test
    void stoppedBuildCountsLateUsageAndHoldsALateAssociationOnce() throws Exception {
        String id = admit("autonomous", 87);
        register(id);
        dispatcher.drain();
        var command = heldCommands.getLast();
        stop(id).statusCode(200);
        // Reproduce a binding first visible to the inbox after the hold scan.
        execute("DELETE FROM work_run_hold_outbox WHERE work_item_id=?", id);
        saga.on(new RunResult.RunStarted(command.runId(), "TEST-late"));
        assertBoundHolds(id);
        var ready = new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40),
                List.of("TEST-file"), Map.of("INPUT", 7L), 9);
        saga.on(ready);
        saga.on(ready);
        verifier.drain();
        assertTrue(verifies.isEmpty());
        assertEquals(1, store.load(id).progress().calls());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertBoundHolds(id);
    }

    @Test
    void stopAfterVerifyClaimPreventsDispatch() throws Exception {
        String id = verifying();
        stopBeforeSend(control, WorkDispatch.Kind.VERIFY);
        verifier.drain();
        verifier.drain();
        assertTrue(verifies.isEmpty());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=? AND state='refused'", id));
    }

    @Test
    void verifySentBeforeStopCanOnlyReportItsTimeOnce() throws Exception {
        String id = verifying();
        verifier.drain();
        long wall = store.load(id).progress().wallSeconds();
        stop(id).statusCode(200);
        var result = passed(verifies.getLast());
        verifyResults.apply(result);
        verifyResults.apply(result);
        verifyResults.recover();
        assertEquals(wall + 1, store.load(id).progress().wallSeconds());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    @Test
    void verificationAfterReadmissionChargesOnlyTheOriginalAttemptOnce() throws Exception {
        String id = verifying();
        verifier.drain();
        var result = passed(verifies.getLast());
        stop(id).statusCode(200);
        assertEquals(200, transitions.resume(id, store.history(id).size(), true).status());
        var next = store.load(id);
        assertNotEquals(result.verification().attemptId(), next.progress().attemptId());
        var wrong = new dev.codespire.contract.event.RunVerification.RunWorkVerified(
                "TEST-other-run", result.work(), result.verification());
        assertEquals("phase_evidence_mismatch", transitions.verified(id, wrong).reason());
        verifyResults.apply(result);
        assertEquals("late_result_already_accounted", transitions.verified(id, result).reason());
        var after = store.load(id);
        assertEquals(next.generation(), after.generation());
        assertEquals(next.phase(), after.phase());
        assertEquals(next.progress().attemptId(), after.progress().attemptId());
        assertEquals(next.progress().execution(), after.progress().execution());
        assertEquals(next.progress().wallSeconds() + 1, after.progress().wallSeconds());
        assertEquals("LATE_VERIFY_RESULT", after.milestone());
    }

    private String verifying() throws Exception {
        String id = admit("autonomous", 84);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40),
                List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        return id;
    }

    @Test
    void stopRefusesPendingVerification() throws Exception {
        String id = verifying();
        String sql = "SELECT count(*) FROM work_verify_effect WHERE work_item_id=? AND state=?";
        assertEquals(1, count(sql, id, "pending"));
        stop(id).statusCode(200);
        assertEquals(1, count(sql, id, "refused"));
        assertBoundHolds(id);
    }

    @Test
    void stopRefusesPendingPublication() throws Exception {
        String id = verifying();
        verifyPassed(id);
        String sql = "SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND state=?";
        assertEquals(1, count(sql, id, "pending"));
        stop(id).statusCode(200);
        assertEquals(1, count(sql, id, "refused"));
        assertBoundHolds(id);
    }
}
