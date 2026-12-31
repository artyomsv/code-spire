package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.BuildDefaults;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkPlanRestartIT extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject EncryptionService encryption;

    private WorkItemControl.ResumeRequest request(String id) {
        var preview = previews.preview(id);
        return new WorkItemControl.ResumeRequest(ResumeOptions.Choice.BACK_TO_PLAN, preview.revision(),
                preview.binding(), " TEST-rebuild ");
    }

    private void base(String head) {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main")).willReturn(okJson(
                "{\"name\":\"main\",\"commit\":{\"sha\":\"" + head + "\"}}")));
    }

    @Test void landRefreshRefusesPlanBeforeReadingItsBase() throws Exception {
        String id = building("autonomous", 291, 2);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertEquals(200, control.resume(id, "TEST-admin", request(id)).status());
        WorkItemEvent waiting = store.load(id);
        int revision = store.history(id).size();
        base("c".repeat(40));
        io.restassured.RestAssured.given().contentType("application/json")
                .body(new WorkGateResource.Revision(waiting.gate().version(), "TEST-refresh", null))
                .post("/api/approvals/" + waiting.gate().id() + "/refresh-land").then().statusCode(409)
                .body("reason", org.hamcrest.Matchers.is("gate_changed"));
        assertEquals(revision, store.history(id).size());
        assertEquals(waiting, store.load(id));
    }

    @Test void staleRestartCannotApproveTheReusedPlan() throws Exception {
        String id = building("autonomous", 291, 2);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertEquals(200, control.resume(id, "TEST-admin", request(id)).status());
        WorkItemEvent waiting = store.load(id);
        assertFalse(waiting.draft().planApproved());
        assertEquals(waiting.preparation().binding(), waiting.gate().artifact());
        assertStaleApprovalStops(id, "plan");
    }

    @Test void rebuildWaitsForOneNewPlanGateEvenUnderAutomaticPolicy() throws Exception {
        String id = building("autonomous", 291, 2);
        String checkpoint = last().runId();
        passStep(id, "1".repeat(40), "TEST-old-step");
        var before = store.load(id);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var stale = request(id);
        String head = "c".repeat(40);
        base(head);
        assertEquals("resume_preview_changed", control.resume(id, "TEST-admin", stale).reason());
        var request = request(id);
        var outcome = control.resume(id, "TEST-admin", request);
        assertEquals(200, outcome.status(), outcome.reason());
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        draftSweep.sweep();
        prepare.drain();
        dispatcher.drain();
        var waiting = store.load(id);
        assertState(waiting, "plan", "waiting_approval", "approval_required");
        assertEquals(before.generation() + 1, waiting.generation());
        assertEquals(waiting.generation(), waiting.gate().generation());
        assertEquals(waiting.preparation().binding(), waiting.gate().artifact());
        assertEquals("main", waiting.preparation().baseBranch());
        assertEquals(head, waiting.preparation().baseCommit());
        assertEquals(before.draft().specification(), waiting.draft().specification());
        assertEquals(before.draft().plan(), waiting.draft().plan());
        assertTrue(waiting.draft().specificationApproved());
        assertFalse(waiting.draft().planApproved());
        assertEquals(WorkSteps.of(2), waiting.steps());
        assertEquals(before.progress().supersedeBuild().withExecution(null).withSteps(0).reserve(true), waiting.progress());
        assertNull(waiting.control().branch());
        assertNull(waiting.control().resumeCheckpointRun());
        assertEquals(head, waiting.control().observedHead());
        assertEquals("TEST-rebuild", waiting.control().note());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", checkpoint));
        assertEquals(1, milestones(id, "OPERATOR_RESUMED"));
        assertEquals(1, milestones(id, "GATE_OPENED"));
        assertEquals(2, draftRuns.size());
        assertEquals(2, heldCommands.size());
        base("d".repeat(40));
        var refused = answer(id, true);
        assertEquals(409, refused.status());
        assertEquals("prepared_base_changed", refused.reason());
        assertEquals(waiting, store.load(id));
        base(head);
        assertEquals(200, answer(id, true).status());
        assertEquals(409, transitions.answer(waiting.gate().id(), 1, "TEST-stale", true, null, "TEST-admin").status());
        dispatcher.drain();
        dispatcher.drain();
        assertEquals(3, heldCommands.size());
        assertEquals(3, store.load(id).progress().runs());
        assertTrue(store.load(id).draft().planApproved());
        assertEquals(head, last().execution().baseCommit());
        assertNull(last().execution().startFromRunId());
        assertEquals(waiting.generation(), last().work().generation());
        assertEquals(0, store.load(id).steps().index());
        assertFalse(last().execution().prompt().contains("TEST-old-step"));
        forge.verify(0, patchRequestedFor(urlPathMatching(".*/pulls/.*")));
    }

    @Test void supersededBuildApprovalCannotAuthorizeTheNewBase() throws Exception {
        String id = started("build-approve", 295);
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(2)));
        var old = store.load(id).gate();
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "release", "codex", model,
                null, null, CHECKS, null, BuildDefaults.GENERATED), "TEST-spec-admin");
        String head = "e".repeat(40);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/release")).willReturn(okJson(
                "{\"name\":\"release\",\"commit\":{\"sha\":\"" + head + "\"}}")));
        var outcome = control.resume(id, "TEST-admin", request(id));
        assertEquals(200, outcome.status(), outcome.reason());
        var waiting = store.load(id);
        assertEquals("release", waiting.preparation().baseBranch());
        assertNotEquals(old.id(), waiting.gate().id());
        assertEquals(409, transitions.answer(old.id(), old.version(), "TEST-obsolete", true, null, "TEST-admin").status());
        assertEquals(waiting, store.load(id));
        assertEquals(200, answer(id, true).status());
        assertState(store.load(id), "build", "waiting_approval", "approval_required");
        dispatcher.drain();
        assertTrue(heldCommands.isEmpty());
        assertEquals(200, answer(id, true).status());
        dispatcher.drain();
        assertEquals(head, last().execution().baseCommit());
        assertNull(last().execution().startFromRunId());
    }

    @Test void insufficientRunsRefuseBeforeDiscardingProgress() throws Exception {
        String id = building("two-runs", 292, 2);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var before = store.history(id);
        assertEquals("maxRunsPerItem", control.resume(id, "TEST-admin", request(id)).reason());
        assertEquals(before, store.history(id));
    }

    @Test void aRestartKeepsTheBuildAndTheRepairsAnAdminGranted() throws Exception {
        String id = building("two-runs", 299, 2);
        var grant = new WorkLimitRaise(1, false, null, null, "TEST-admin", "TEST-one more build", null, 5);
        transitions.underLock(id, (connection, history, current) -> {
            store.appendDecision(connection, history, current.raised(grant, current.admittedLimits()), "TEST-raise");
            return null;
        });
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var before = store.load(id);
        var outcome = control.resume(id, "TEST-admin", request(id));
        assertEquals(200, outcome.status(), outcome.reason());
        var waiting = store.load(id);
        assertEquals(grant, waiting.raise());
        assertEquals(before.repairsLeft(), waiting.repairsLeft());
        assertEquals(3, waiting.policy().limits().maxRunsPerItem());
        assertEquals(before.admittedLimits(), waiting.admittedLimits());
    }

    @Test void changedStoredPlanCannotFallBackToRegeneration() throws Exception {
        String id = building("autonomous", 293, 2);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var before = store.history(id);
        var request = request(id);
        var planId = store.load(id).draft().plan().storedId();
        executeWith("UPDATE work_item_artifact SET body=? WHERE id=?",
                encryption.encrypt(plan(1).getBytes(StandardCharsets.UTF_8), "work-item-artifact:" + planId), planId);
        assertEquals("artifacts_changed", control.resume(id, "TEST-admin", request).reason());
        assertEquals(before, store.history(id));
        assertEquals(2, draftRuns.size());
    }

    @Test void anUnobservedProposalBlocksRestartEvenWithoutAPullRequestNumber() throws Exception {
        String id = building("autonomous", 294, 1);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var request = request(id);
        executeWith("""
                INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state,permit,request)
                VALUES (?,?,?,?,'proposing',?,?)
                """, last().work().buildAttemptId(), id, last().work().generation(), last().runId(), new byte[]{1}, new byte[]{2});
        assertEquals("readmission_publication_unconfirmed", control.resume(id, "TEST-admin", request).reason());
        var startOver = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.START_OVER, request.expectedRevision(),
                request.binding(), request.note());
        assertEquals("readmission_publication_unconfirmed", control.resume(id, "TEST-admin", startOver).reason());
        assertEquals("suspended", store.load(id).workflowStatus());
    }
}
