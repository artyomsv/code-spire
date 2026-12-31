package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckFailureIT extends WorkReviewRecheckFixture {

    @Test void resumeStartsOnlyReviewWhenTheRepairProducedNoCheckpoint() throws Exception {
        String id = delivered(61);
        RunResult.RunFailed failure = noCheckpoint(id);
        assertFailedRepair(id, failure.runId());
        WorkItemEvent before = store.load(id);
        long attempts = count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", id);
        long effects = count("SELECT count(*) FROM work_run_effect WHERE work_item_id=?", id);

        resumeReview(id).statusCode(200);

        WorkItemEvent after = store.load(id);
        assertEquals("active", after.workflowStatus());
        assertEquals("review", after.phase());
        assertEquals(before.generation(), after.generation());
        assertEquals(before.progress().execution(), after.progress().execution());
        assertEquals(HEAD, after.progress().execution().head());
        assertEquals(attempts + 1, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", id));
        assertEquals(1, count("""
                SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND generation=? AND id=?
                  AND phase='review' AND state='started'
                """, id, before.generation(), after.progress().attemptId()));
        assertEquals(effects, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=?", id));
        assertEquals(1, fixResource.get(id).rounds().size());
        assertFalse(fixResource.get(id).rounds().getFirst().superseded());

        observer.advance(id);
        String replacement = dispatchedFix().runId();
        assertNotEquals(failure.runId(), replacement);
        assertEquals(2, fixResource.get(id).rounds().size());
        assertTrue(fixResource.get(id).rounds().getFirst().superseded());
    }

    private void assertFailedRepair(String id, String run) throws Exception {
        WorkReviewFixRows.Batch round = reviewFixes.list(id, store.load(id).generation()).getFirst();
        assertEquals("review_fix_checks_left", round.reason());
        assertEquals("checks", round.targetKind());
        assertEquals(List.of("check:1", "check:2"), round.targets().stream().map(WorkReviewFixPrompt.Target::key).toList());
        assertEquals(List.of(new WorkReviewFixPrompt.Left(2, "TEST no location")), round.left());
        assertNull(round.fixedHead());
        assertEquals(1, count("""
                SELECT count(*) FROM work_run_effect e
                  JOIN work_phase_attempt a ON a.id=e.attempt_id
                  JOIN factory_run r ON r.run_id=e.run_id
                 WHERE e.work_item_id=? AND e.run_id=? AND a.phase='build' AND a.state='completed'
                   AND e.state='sent' AND e.result_processed AND e.result_payload IS NOT NULL
                   AND position(convert_to('TEST no location','UTF8') in e.result_payload)=0
                   AND NOT e.ready_processed AND e.ready_payload IS NULL
                   AND r.status='failed' AND r.failure_cause='WORKER_FAILED' AND r.ended_at IS NOT NULL
                   AND r.checkpoint_head IS NULL AND r.work_ready_at IS NULL AND r.pushed_ref IS NULL
                """, id, run));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", run));
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE run_id=?", run));
    }
}
