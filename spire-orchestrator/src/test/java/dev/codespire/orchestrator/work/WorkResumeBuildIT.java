package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification.RunWorkVerified;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkResumeBuildIT extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;

    @Test
    void continueRetriesOnlyStepTwoAndAccountsAnObsoleteReadyOnce() throws Exception {
        String id = building("autonomous", 221, 2);
        RunCommand.ExecuteWorkRun first = last();
        passStep(id, "1".repeat(40), "TEST-first");
        RunCommand.ExecuteWorkRun interrupted = last();
        WorkItemEvent before = store.load(id);
        WorkItemEvent queued = resume(id, first, interrupted);
        assertEquals(before.generation(), queued.generation());
        assertEquals(before.draft(), queued.draft());
        assertEquals(before.preparation(), queued.preparation());
        assertEquals(before.steps(), queued.steps());
        dispatcher.drain();
        dispatcher.drain();
        RunCommand.ExecuteWorkRun retry = last();
        assertNotEquals(interrupted.work().buildAttemptId(), retry.work().buildAttemptId());
        assertEquals(first.runId(), retry.execution().startFromRunId());
        assertEquals("1".repeat(40), retry.execution().startFromHead());
        assertTrue(retry.checkpointRequired());
        assertTrue(retry.execution().prompt().contains("TEST-first"));
        assertEquals(List.of(0, 1, 1), integers("SELECT step_index FROM factory_run WHERE work_item_id=? AND kind='BUILD' ORDER BY step_index", id));
        lateReady(id, queued, interrupted);
        finish(id, retry);
    }

    @Test void takeoverKeepsVerifiedStepWhileSummaryIsPending() throws Exception {
        String id = building("autonomous", 221, 2);
        var first = last();
        saga.on(ready(first, "1".repeat(40), "TEST-first"));
        execute("DELETE FROM work_step_summary WHERE work_item_id=?", id);
        execute("UPDATE work_run_effect SET ready_processed=false WHERE run_id=?", first.runId());
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", first.runId()));
        var preview = previews.preview(id);
        assertEquals(first.runId(), preview.retry().checkpointRun());
        bridge.recover();
        var ready = previews.preview(id);
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                ready.revision(), ready.binding(), "TEST-retry");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        dispatcher.drain();
        assertEquals(first.runId(), last().execution().startFromRunId());
        assertTrue(last().execution().prompt().contains("TEST-first"));
    }

    /** An empty step makes no commit, so its run carries the bundle of the step before it. */
    @Test void takeoverBeforeAnEmptyStepIsAcknowledgedKeepsItsBundle() throws Exception {
        String id = building("autonomous", 221, 3);
        passStep(id, "1".repeat(40), "TEST-first");
        RunCommand.ExecuteWorkRun empty = last();
        saga.on(ready(empty, "1".repeat(40), "TEST-empty"));
        assertEquals(2, store.load(id).steps().index());
        execute("DELETE FROM work_step_summary WHERE run_id=?", empty.runId());
        execute("UPDATE work_run_effect SET ready_processed=false WHERE run_id=?", empty.runId());
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", empty.runId()));
        assertEquals(empty.runId(), previews.preview(id).retry().checkpointRun());
        bridge.recover();
        WorkResumePreview.Preview ready = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                ready.revision(), ready.binding(), "TEST-retry");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        dispatcher.drain();
        assertEquals(empty.runId(), last().execution().startFromRunId());
        assertEquals("1".repeat(40), last().execution().startFromHead());
    }

    private WorkItemEvent resume(String id, RunCommand.ExecuteWorkRun first, RunCommand.ExecuteWorkRun interrupted) throws Exception {
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", interrupted.runId()));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", first.runId()));
        WorkResumePreview.Preview preview = previews.preview(id);
        assertEquals(new WorkStepAssembly.Retry(2, 2, first.runId(), "1".repeat(40), null), preview.retry());
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(),
                preview.binding(), "TEST-retry");
        WorkItemTransitions.Outcome result = control.resume(id, "TEST-admin", request);
        assertEquals(200, result.status(), result.reason());
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        WorkItemEvent queued = store.load(id);
        assertEquals(3, queued.progress().runs());
        assertEquals("TEST-admin", queued.control().operator());
        assertEquals("TEST-retry", queued.control().note());
        assertEquals(first.runId(), queued.control().resumeCheckpointRun());
        assertEquals("1".repeat(40), queued.control().observedHead());
        assertEquals(1, milestones(id, "OPERATOR_RESUMED"));
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='pending'", id));
        return queued;
    }

    private void lateReady(String id, WorkItemEvent queued, RunCommand.ExecuteWorkRun interrupted) throws Exception {
        RunResult.RunWorkReady late = ready(interrupted, "f".repeat(40), "TEST-obsolete");
        saga.on(late);
        saga.on(late);
        assertEquals(1, milestones(id, "LATE_BUILD_RESULT"));
        assertEquals(queued.progress().wallSeconds() + 9, store.load(id).progress().wallSeconds());
        assertEquals(queued.progress().calls() + 1, store.load(id).progress().calls());
        assertEquals(queued.steps(), store.load(id).steps());
        assertEquals(queued.progress().attemptId(), store.load(id).progress().attemptId());
        assertEquals(0, count("SELECT count(*) FROM work_step_summary WHERE run_id=?", interrupted.runId()));

        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", interrupted.runId()));
    }

    private void finish(String id, RunCommand.ExecuteWorkRun retry) throws Exception {
        RunResult.RunWorkReady ready = ready(retry, "2".repeat(40), "TEST-retried");
        saga.on(ready);
        saga.on(ready);
        verifier.drain();
        RunWorkVerified verified = passed(verifies.getLast());
        verifyResults.apply(verified);
        verifyResults.apply(verified);
        dispatcher.drain();
        WorkItemEvent after = store.load(id);
        assertEquals("deliver", after.phase());
        assertEquals(2, after.steps().index());
        assertEquals(2, after.progress().steps());
        assertEquals(3, after.progress().runs());
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", retry.runId()));
        assertEquals(3, heldCommands.size());
        assertEquals(2, milestones(id, "STEP_COMPLETED"));
        assertEquals(retry.runId(), after.progress().execution().runId());
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }
}
