package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand.ExecuteWorkDraftRun;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkDraftRetryCancellationIT extends WorkDraftRetryFixture {
    @ParameterizedTest
    @ValueSource(strings = {"stop", "suspend", "revision", "setup", "source", "ticket", "policy", "attempt", "regenerate"})
    void anInterveningChangeCancelsTheSchedule(String change) throws Exception {
        String id = started("spec-approve", 155);
        saga.on(failure(dispatched().runId()));
        time = time.plusSeconds(60);
        WorkDraftRetries.Due stale = retries.due(100).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        switch (change) {
            case "stop" -> assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                    "TEST-admin", "TEST-stop")).status());
            case "suspend" -> control.suspend(id, "tracker", "TEST-suspend-" + UUID.randomUUID(), "900123", null);
            case "revision" -> executeWith("UPDATE work_prepare_effect SET retry_revision=retry_revision+1 WHERE work_item_id=?", id);
            case "setup" -> executeWith("UPDATE repository_build_defaults SET revision=revision+1 WHERE repository_id=?", repository);
            case "source" -> executeWith("UPDATE work_source SET enabled=false,revision=revision+1 WHERE id=?", source);
            case "ticket" -> stubTicket("spec-approve", 155, "TEST-changed");
            case "policy" -> executeWith("UPDATE work_repository_policy SET revision=revision+1 WHERE repository_id=?", repository);
            case "attempt" -> executeWith("UPDATE work_phase_attempt SET state='superseded' WHERE id=?", stale.attempt());
            case "regenerate" -> assertEquals(200, draftsUnderLock.regenerate(id, store.history(id).size()).status());
            default -> fail(change);
        }
        if (List.of("stop", "suspend", "attempt", "revision").contains(change)) {
            assertNull(shown(id, "spec").earliestStart());
            assertFalse(resource.get(id).preparing());
        }
        retries.start(stale);
        if (!"regenerate".equals(change)) draftSweep.sweep();
        assertNotEquals("draft_retry_pending", store.load(id).reason());
        assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND retry_at IS NOT NULL", id));
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=?", id));
        if ("regenerate".equals(change)) {
            assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
            draftSweep.sweep();
            ExecuteWorkDraftRun fresh = dispatched();
            assertEquals(stale.generation() + 1, fresh.draft().generation());
            assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND transient_of IS NOT NULL", id));
        }
    }

    @Test
    void refusedStartOverCannotReviveASuspendedDraftRetry() throws Exception {
        String id = started("spec-approve", 161);
        saga.on(failure(dispatched().runId()));
        time = time.plusSeconds(60);
        WorkDraftRetries.Due due = retries.due(100).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        control.suspend(id, "tracker", "TEST-suspend-" + UUID.randomUUID(), "900123", null);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.START_OVER,
                preview.revision(), preview.binding(), "TEST-restart");
        WorkItemTransitions.Outcome outcome = control.resume(id, "TEST-admin", request);
        assertEquals(409, outcome.status());
        assertEquals("resume_choice_not_supported", outcome.reason());
        retries.start(due);
        draftSweep.sweep();
        prepare.drain();
        assertState(store.load(id), "spec", "suspended", "human_takeover");
        assertEquals(due.generation(), store.load(id).generation());
        assertEquals(1, draftRuns.size());
        assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND transient_of IS NOT NULL", id));
    }

    @Test
    void aQueuedRetryCannotBuyAChangedTicket() throws Exception {
        String id = started("spec-approve", 159);
        saga.on(failure(dispatched().runId()));
        advance(60);
        assertState(store.load(id), "spec", "active", "phase_started");
        stubTicket("spec-approve", 159, "TEST-edited-after-sweep");
        prepare.drain();
        assertState(store.load(id), "spec", "stopped", "draft_inputs_changed");
        assertEquals(1, draftRuns.size());
    }
}
