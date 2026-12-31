package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult.RunFailed;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkDraftFailureIT extends WorkPlanRunFixture {
    @Inject WorkDraftResults results;
    @Inject WorkDraftTransitions draftTransitions;
    @Inject WorkItemControl control;

    private static RunFailed failure(String runId, String cause, boolean retryable) {
        String detail = retryable ? "TEST IMAGE_UNAVAILABLE HTTP 503" : "TEST CREDENTIAL_REJECTED HTTP 403";
        return new RunFailed(runId, cause, detail, retryable, Map.of("INPUT", 10L), List.of());
    }

    @ParameterizedTest
    @CsvSource({
            "spec,IMAGE_UNAVAILABLE,IMAGE_UNAVAILABLE,true",
            "plan,provider_error,MODEL_UNAVAILABLE,true",
            "spec,HARNESS_EXIT_NONZERO,AGENT_FAILED,false",
            "plan,NO_MODEL_RESPONSE,MODEL_UNAVAILABLE,true",
            "spec,CREDENTIAL_REJECTED,CREDENTIAL_REJECTED,false",
            "plan,CREDENTIAL_REJECTED,CREDENTIAL_REJECTED,false",
            "spec,'  Out_Of_Memory  ',SANDBOX_LOST,false",
            "plan,TEST-unknown,UNCLASSIFIED,false"
    })
    void firstFailureSurvivesRecoveryAndRedelivery(String phase, String raw, String normalized, boolean eligible) throws Exception {
        String id = phase.equals("spec") ? started("spec-approve", 148) : planRunning("plan-approve", 149);
        var command = dispatched();
        String runId = command.runId();
        int sent = draftRuns.size();
        long calls = store.load(id).progress().calls();
        RunFailed failed = failure(runId, raw, !eligible);
        saga.on(failed);
        var parked = store.load(id);
        assertState(parked, phase, "awaiting_input", eligible ? "draft_retry_pending" : "draft_run_failed");
        assertEquals(eligible, resource.get(id).preparing());
        assertEquals(calls + 1, parked.progress().calls());
        assertEquals("completed", parked.progress().attemptState());
        assertOutcome(runId, normalized, eligible, "done");

        // Simulate an inbox left open after the item decision. A conflicting delivery cannot replace the payload.
        executeWith("UPDATE work_prepare_effect SET result_processed=false,state='sent',failure_cause=NULL,failure_transient=NULL WHERE run_id=?", runId);
        assertTrue(results.store(failure(runId, eligible ? "CREDENTIAL_REJECTED" : "IMAGE_UNAVAILABLE", eligible)));
        results.recover();
        assertOutcome(runId, normalized, eligible, "done");
        saga.on(failed);
        draftSweep.sweep();
        prepare.drain();
        assertEquals(parked.progress(), store.load(id).progress());
        assertEquals(1, milestones(id, "DRAFT_RUN_FAILED"));
        assertEquals(0, milestones(id, "LATE_DRAFT_RESULT"));
        assertEquals(sent, draftRuns.size());
        assertEquals(sent, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=?", id));
        assertOutcome(runId, normalized, eligible, "done");

        if (!eligible) {
            assertEquals(200, draftTransitions.regenerate(id, store.history(id).size()).status());
            assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
        }
    }

    @Test
    void lateFailureAccountsOnceAndRemainsRefused() throws Exception {
        String id = started("spec-approve", 150);
        String runId = dispatched().runId();
        control.suspend(id, "tracker", "TEST-takeover-" + UUID.randomUUID(), "900123", null);
        long calls = store.load(id).progress().calls();
        RunFailed failed = failure(runId, "EVICTED", false);
        saga.on(failed);
        executeWith("UPDATE work_prepare_effect SET result_processed=false WHERE run_id=?", runId);
        results.recover();
        saga.on(failed);
        assertOutcome(runId, "SANDBOX_LOST", true, "refused");
        assertEquals(calls + 1, store.load(id).progress().calls());
        assertEquals(1, milestones(id, "LATE_DRAFT_RESULT"));
        assertEquals("suspended", store.load(id).workflowStatus());
    }

    private void assertOutcome(String runId, String cause, boolean eligible, String state) throws Exception {
        assertEquals(1, count("""
                SELECT count(*) FROM work_prepare_effect WHERE run_id=? AND result_processed
                   AND failure_cause=? AND failure_transient=? AND state=?
                """, runId, cause, eligible, state));
    }
}
