package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class ReviewPublicationIT extends WorkReviewFixFixture {
    @Test
    void aForgeRefusalHandsOverOnceWithoutRecordingAStop() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        RunResult.RunFailed failed = new RunResult.RunFailed(fix.runId(), "PUSH_REJECTED",
                "refs/heads/TEST-secret", false, Map.of("INPUT", 7L), List.of());
        saga.on(failed);
        delivery.advance(attempt);
        int size = store.history(id).size();
        saga.on(failed);
        delivery.advance(attempt);
        assertEquals(size, store.history(id).size());
        handedAtReview(id, "review_fix_forge_refused", HEAD);
        assertEquals("UNKNOWN", runs.find(fix.runId()).orElseThrow().failureDetail());
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals("review_fix_forge_refused", batchColumn(id, 1, "reason"));
        assertEquals("UNKNOWN", fixResource.get(id).rounds().getFirst().note());
        List<WorkItemEvent> events = WorkItemTransitions.facts(store.history(id));
        assertFalse(events.toString().contains("TEST-secret"));
        assertFalse(events.stream().anyMatch(event -> "stopped".equals(event.workflowStatus())));
        assertTrue(fixResource.get(id).stoppable());
    }

    @Test
    void refusalWithoutReadinessAlsoKeepsTheSafeCategory() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        saga.on(new RunResult.RunFailed(fix.runId(), "PUSH_REJECTED", "INTERNAL", false, Map.of("INPUT", 7L), List.of()));
        handedAtReview(id, "review_fix_forge_refused", HEAD);
        assertEquals("INTERNAL", batchColumn(id, 1, "note"));
    }

    @Test
    void transportFailureIsNeitherARefusalNorAStop() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFailed(fix.runId(), "PUSH_TRANSPORT_FAILED", "TEST-secret", true, Map.of("INPUT", 7L), List.of()));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_publication_failed", HEAD);
        assertEquals("PUSH_TRANSPORT_FAILED", batchColumn(id, 1, "note"));
    }

    @Test
    void cancelledPublicationStillReleasesTheBuild() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFailed(fix.runId(), "CANCELLED", "TEST-stop", false, Map.of("INPUT", 7L), List.of()));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_stopped", HEAD);
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", fix.runId()));
    }
}
