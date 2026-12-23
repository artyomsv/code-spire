package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkStepAssemblyIT extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject WorkStepAssembly steps;

    private WorkResumePreview.Preview suspend(String id) {
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        return previews.preview(id);
    }

    private WorkItemTransitions.Outcome resume(String id, WorkResumePreview.Preview preview) {
        return control.resume(id, "TEST-admin", new WorkItemControl.ResumeRequest(
                ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-retry"));
    }

    private void refused(String id, WorkResumePreview.Preview preview, String reason) {
        var before = store.history(id);
        assertTrue(previews.preview(id).choices().getFirst().refusals().contains(reason));
        var outcome = resume(id, preview);
        assertEquals(409, outcome.status());
        assertEquals(reason, outcome.reason());
        assertEquals(before, store.history(id));
        assertTrue(queueKinds().isEmpty());
    }

    @Test void firstStepUsesThePinnedBase() throws Exception {
        String id = building("autonomous", 222, 2);
        var preview = suspend(id);
        assertEquals(new WorkStepAssembly.Retry(1, 2, null, HEAD, null), preview.retry());
        assertEquals(200, resume(id, preview).status());
        dispatcher.drain();
        assertEquals(HEAD, last().execution().baseCommit());
        assertNull(last().execution().startFromRunId());
        assertEquals(2, store.load(id).progress().runs());
    }

    @Test void onlyEmptyStepsLeaveTheNextStepAtTheBase() throws Exception {
        String id = building("autonomous", 223, 3);
        saga.on(new RunResult.RunWorkReady(last().runId(), last().work(), HEAD, List.of(), Map.of("INPUT", 1L), 9)
                .withEmpty(true));
        dispatcher.drain();
        var preview = suspend(id);
        assertEquals(new WorkStepAssembly.Retry(2, 3, null, HEAD, null), preview.retry());
        assertEquals(new ResumeBudget.Cost(1, 2, false), preview.choices().getFirst().builds());
        assertEquals(200, resume(id, preview).status());
        dispatcher.drain();
        assertNull(last().execution().startFromRunId());
        assertEquals(HEAD, last().execution().baseCommit());
        assertEquals(1, store.load(id).steps().index());
    }

    @Test void anEmptyStepOnAChainHoldsTheNewestBundle() throws Exception {
        String id = building("autonomous", 224, 3);
        passStep(id, "1".repeat(40), "TEST-first");
        var empty = last();
        saga.on(ready(empty, "1".repeat(40), "TEST-empty"));
        dispatcher.drain();
        var preview = suspend(id);
        assertEquals(new WorkStepAssembly.Retry(3, 3, empty.runId(), "1".repeat(40), null), preview.retry());
        assertEquals(200, resume(id, preview).status());
        dispatcher.drain();
        assertEquals(empty.runId(), last().execution().startFromRunId());
        assertTrue(last().checkpointRequired());
    }

    @Test void aRetryOfAFailedVerifyUsesItsOwnParkedRun() throws Exception {
        String id = building("autonomous", 225, 2);
        passStep(id, "1".repeat(40), "TEST-first");
        var failed = last();
        failVerify(id, "2".repeat(40), "TEST-second");
        assertEquals(200, retry(id).status());
        dispatcher.drain();
        var preview = suspend(id);
        assertEquals(failed.runId(), preview.retry().checkpointRun());
        assertEquals(200, resume(id, preview).status());
        dispatcher.drain();
        assertEquals(failed.runId(), last().execution().startFromRunId());
        assertEquals("2".repeat(40), last().execution().startFromHead());
        assertTrue(last().checkpointRequired());
    }

    @Test void oneRemainingRunCannotPayForTwoSteps() throws Exception {
        String id = building("three-runs", 226, 3);
        passStep(id, "1".repeat(40), "TEST-first");
        var preview = suspend(id);
        assertEquals(new ResumeBudget(2, 3, 1), preview.runs());
        assertEquals(new ResumeBudget.Cost(1, 2, true), preview.choices().getFirst().builds());
        refused(id, preview, "maxRunsPerItem");
    }

    @Test void aMovedBaseCannotReplaceTheApprovedChain() throws Exception {
        String id = building("autonomous", 227, 2);
        passStep(id, "1".repeat(40), "TEST-first");
        var preview = suspend(id);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main")).willReturn(okJson(
                mapper.createObjectNode().put("name", "main").set("commit",
                        mapper.createObjectNode().put("sha", "e".repeat(40))).toString())));
        refused(id, preview, "prepared_base_changed");
    }

    @Test void lostOrCrossedEvidenceNeverFallsBackToTheBase() throws Exception {
        String id = building("autonomous", 228, 2);
        var first = last();
        passStep(id, "1".repeat(40), "TEST-first");
        var preview = suspend(id);
        var item = store.load(id);
        try (var c = dataSource.getConnection()) {
            assertEquals("step_checkpoint_lost", steps.retry(c, item.stepped(
                    item.steps().lostCheckpoint(first.runId()))).refusal());
        }
        execute("UPDATE factory_run SET checkpoint_head=repeat('f',40) WHERE run_id=?", first.runId());
        refused(id, preview, "step_chain_mismatch");
    }

    @Test void lateLossBetweenPreviewAndPostBlocksTheRetry() throws Exception {
        String id = building("autonomous", 229, 2);
        passStep(id, "1".repeat(40), "TEST-first");
        var preview = suspend(id);
        execute("UPDATE factory_run SET status='cancelled', ended_at=now() WHERE run_id=?", preview.retry().checkpointRun());
        refused(id, preview, "checkpoint_unconfirmed");
    }

    @Test void aCheckpointLostInTheQueueStopsBeforeDispatch() throws Exception {
        String id = building("autonomous", 230, 2);
        passStep(id, "1".repeat(40), "TEST-first");
        var preview = suspend(id);
        assertEquals(200, resume(id, preview).status());
        execute("UPDATE factory_run SET status='cancelled', ended_at=now() WHERE run_id=?", preview.retry().checkpointRun());
        dispatcher.drain();
        assertState(store.load(id), "build", "stopped", "checkpoint_unconfirmed");
        assertEquals(2, heldCommands.size());
    }
}
