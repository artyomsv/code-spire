package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkDraft;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.orchestrator.factory.BuildDefaults;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkStartOverIT extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject WorkDraftTransitions draftTransitions;

    private WorkItemControl.ResumeRequest request(String id) {
        var preview = previews.preview(id);
        return new WorkItemControl.ResumeRequest(ResumeOptions.Choice.START_OVER, preview.revision(),
                preview.binding(), " TEST-new-ticket ");
    }

    @Test void aDraftImageRefusalBlocksOnlyStartOver() throws Exception {
        String id = building("three-runs", 296, 2);
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        io.quarkus.test.junit.QuarkusMock.installMockForType(new BuildSetupChecks() {
            @Override String refusal(BuildDefaults.Defaults setup) { return null; }
            @Override String draftRefusal(BuildDefaults.Defaults setup) { return "model_disabled"; }
        }, BuildSetupChecks.class);
        var preview = previews.preview(id);
        assertTrue(preview.choices().getLast().refusals().contains("model_disabled"));
        assertFalse(preview.choices().get(1).refusals().contains("model_disabled"));
    }

    @Test void noBuildLeftRefusesStartOverBeforeAnythingIsDiscarded() throws Exception {
        String id = building("two-runs", 300, 1);
        failVerify(id, "1".repeat(40), "TEST-first-try");
        assertEquals(200, retry(id).status());
        dispatcher.drain();
        assertEquals(2, store.load(id).progress().runs());
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var before = store.history(id);
        assertTrue(previews.preview(id).choices().getLast().refusals().contains("maxRunsPerItem"));
        assertEquals(409, control.resume(id, "TEST-admin", request(id)).status());
        assertEquals(before, store.history(id));
    }

    @Test void redraftsFromEditedTicketAndFitsTheRemainingRun() throws Exception {
        String id = building("three-runs", 296, 2);
        String checkpoint = last().runId();
        passStep(id, "1".repeat(40), "TEST-obsolete");
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var before = store.load(id);
        var stale = request(id);
        assertEquals("readmission_unavailable", draftTransitions.regenerate(id, stale.expectedRevision()).reason());
        stubTicket("three-runs", 296, "TEST-revised requirements");
        assertEquals("resume_preview_changed", control.resume(id, "TEST-admin", stale).reason());
        assertEquals(before, store.load(id));

        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "release", "codex", model,
                null, null, CHECKS, null, BuildDefaults.GENERATED), "TEST-spec-admin");
        String head = "e".repeat(40);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/release")).willReturn(okJson(
                "{\"name\":\"release\",\"commit\":{\"sha\":\"" + head + "\"}}")));
        var command = request(id);
        var outcome = control.resume(id, "TEST-admin", command);
        assertEquals(200, outcome.status(), outcome.reason());
        assertEquals(409, control.resume(id, "TEST-admin", command).status());
        var fresh = store.load(id);
        assertState(fresh, "spec", "awaiting_input", "specification_to_write");
        assertEquals(before.generation() + 1, fresh.generation());
        assertEquals(before.admittedLimits(), fresh.admittedLimits());
        assertEquals(before.progress().supersedeBuild().reserve(false).withSteps(0).withExecution(null), fresh.progress());
        assertEquals(WorkDraft.admitted(), fresh.draft());
        assertNull(fresh.preparation());
        assertNull(fresh.steps());
        assertNull(fresh.gate());
        assertNull(fresh.control().branch());
        assertNull(fresh.control().resumeCheckpointRun());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", checkpoint));
        assertEquals(1, milestones(id, "OPERATOR_RESUMED"));
        var resumed = WorkItemTransitions.facts(store.history(id)).stream()
                .filter(event -> "OPERATOR_RESUMED".equals(event.milestone())).findFirst().orElseThrow();
        assertEquals("resume_start_over", resumed.reason());
        assertEquals("TEST-admin", resumed.control().operator());
        assertEquals("TEST-new-ticket", resumed.control().note());
        assertEquals(head, resumed.control().observedHead());

        draftSweep.sweep();
        var spec = dispatched();
        assertEquals(fresh.generation(), spec.draft().generation());
        assertEquals(head, spec.execution().baseCommit());
        assertTrue(spec.execution().prompt().contains("TEST-revised requirements"));
        String revised = SPEC.replace("TEST-outcome", "TEST-revised outcome");
        saga.on(artifact(spec, revised));
        draftSweep.sweep();
        var planRun = dispatched();
        assertTrue(planRun.execution().prompt().contains("TEST-revised outcome"));
        String digest = WorkPreparation.digest(revised);
        saga.on(artifact(planRun, plan(2).replace(WorkPreparation.digest(SPEC), digest)));
        assertState(store.load(id), "plan", "active", "phase_started");
        assertEquals(2, store.load(id).progress().runs());
        assertNull(store.load(id).preparation());
        saga.on(artifact(dispatched(), plan(1).replace(WorkPreparation.digest(SPEC), digest)));
        dispatcher.drain();
        assertEquals(3, heldCommands.size());
        assertEquals(3, store.load(id).progress().runs());
        assertEquals(WorkSteps.of(1), store.load(id).steps());
        assertEquals("release", store.load(id).preparation().baseBranch());
        assertEquals(head, last().execution().baseCommit());
        assertEquals(fresh.generation(), last().work().generation());
        assertNull(last().execution().startFromRunId());
        assertFalse(last().execution().prompt().contains("TEST-obsolete"));
        forge.verify(0, patchRequestedFor(urlPathMatching(".*/pulls/.*")));
    }

    @Test
    void startOverRequiresFreshPlanApprovalEvenForIdenticalText() throws Exception {
        String id = started("plan-approve", 298);
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(1)));
        var old = store.load(id).gate();
        assertEquals(200, answer(id, true).status());
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        var preview = previews.preview(id);
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.START_OVER,
                preview.revision(), preview.binding(), "TEST-redraft");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        draftSweep.sweep();
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(1)));

        var waiting = store.load(id);
        assertState(waiting, "plan", "waiting_approval", "plan_written");
        assertFalse(waiting.draft().planApproved());
        assertNull(waiting.preparation());
        assertNotEquals(old.id(), waiting.gate().id());
        assertEquals(old.generation() + 1, waiting.generation());
        assertEquals(1, waiting.progress().runs());
        assertEquals(409, transitions.answer(old.id(), old.version(), "TEST-stale", true, null, "TEST-admin").status());
        assertEquals(waiting, store.load(id));
        assertEquals(200, answer(id, true).status());
        assertState(store.load(id), "build", "active", "phase_started");
        assertEquals(2, store.load(id).progress().runs());
    }

    @Test void oldBuildGateCannotAuthorizeFreshDrafts() throws Exception {
        String id = started("build-approve", 297);
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(1)));
        var old = store.load(id).gate();
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertEquals(200, control.resume(id, "TEST-admin", request(id)).status());
        draftSweep.sweep();
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(1)));
        var waiting = store.load(id);
        assertState(waiting, "build", "waiting_approval", "approval_required");
        assertNotEquals(old.id(), waiting.gate().id());
        assertEquals(409, transitions.answer(old.id(), old.version(), "TEST-old", true, null, "TEST-admin").status());
        dispatcher.drain();
        assertEquals(waiting, store.load(id));
        assertTrue(heldCommands.isEmpty());
        assertEquals(200, answer(id, true).status());
        dispatcher.drain();
        assertEquals(1, heldCommands.size());
    }
}
