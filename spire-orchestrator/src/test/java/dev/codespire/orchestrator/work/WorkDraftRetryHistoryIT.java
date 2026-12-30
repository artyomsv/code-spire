package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand.ExecuteWorkDraftRun;
import dev.codespire.contract.event.RunResult.RunFailed;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkDraftRetryHistoryIT extends WorkDraftRetryFixture {
    @Test
    void onlyAValidScheduleCountsAsPreparingInTheListAndDetail() throws Exception {
        String id = started("spec-approve", 163);
        ExecuteWorkDraftRun command = dispatched();
        saga.on(failure(command.runId()));
        WorkItemListParams params = new WorkItemListParams();
        params.repo = repository.toString();
        params.status = "preparing";
        WorkItemResource.View row = resource.list(params).items().stream().filter(item -> id.equals(item.id())).findFirst().orElseThrow();
        assertTrue(row.preparing());
        assertNull(row.draftRetries());
        assertNull(resource.get(id).automaticRetry());
        assertNotNull(shown(id, "spec").earliestStart());

        executeWith("UPDATE work_prepare_effect SET retry_ordinal=2 WHERE run_id=?", command.runId());
        assertNull(shown(id, "spec").earliestStart());
        assertFalse(resource.get(id).preparing());
        assertTrue(resource.list(params).items().stream().noneMatch(item -> id.equals(item.id())));
        executeWith("UPDATE work_prepare_effect SET retry_ordinal=1 WHERE run_id=?", command.runId());
        try (NoticeTap tap = NoticeTap.listen()) {
            executeWith("UPDATE work_phase_attempt SET state='superseded' WHERE id=?", command.draft().attemptId());
            assertTrue(tap.drain(Duration.ofMillis(500)).contains(id));
            assertNull(shown(id, "spec").earliestStart());
        }
    }

    @Test
    void legacyFailuresKeepTheirOutcomeAndDispatchChangesNotifyThePage() throws Exception {
        String id = started("spec-approve", 162);
        ExecuteWorkDraftRun command = dispatched();
        saga.on(new RunFailed(command.runId(), "CREDENTIAL_REJECTED", "TEST", false, Map.of("INPUT", 10L), List.of()));
        WorkDraftHistory.Phase terminal = shown(id, "spec");
        assertEquals(0, terminal.used());
        assertNull(terminal.earliestStart());
        assertEquals("CREDENTIAL_REJECTED", terminal.attempts().getFirst().cause());
        executeWith("UPDATE work_prepare_effect SET failure_cause=NULL,failure_transient=NULL WHERE run_id=?", command.runId());
        WorkDraftHistory.Attempt legacy = shown(id, "spec").attempts().getFirst();
        assertNull(legacy.cause());
        assertEquals("failed", legacy.outcome());
        try (NoticeTap tap = NoticeTap.listen()) {
            executeWith("UPDATE work_prepare_effect SET run_id='TEST-dispatch' WHERE run_id=?", command.runId());
            assertTrue(tap.drain(Duration.ofMillis(500)).contains(id));
            assertEquals("TEST-dispatch", shown(id, "spec").attempts().getFirst().runId());
        }
    }

    @Test
    void aHistoricalFailureWithNoScheduleStaysParked() throws Exception {
        String id = started("spec-approve", 158);
        ExecuteWorkDraftRun command = dispatched();
        saga.on(new RunFailed(command.runId(), "CREDENTIAL_REJECTED", "TEST", false, Map.of("INPUT", 10L), List.of()));
        executeWith("UPDATE work_prepare_effect SET failure_transient=true,failure_cause='IMAGE_UNAVAILABLE' WHERE run_id=?",
                command.runId());
        results.recover();
        advance(3600);
        assertState(store.load(id), "spec", "awaiting_input", "draft_run_failed");
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=?", id));
    }
}
