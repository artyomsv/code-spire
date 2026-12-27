package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.work.ResumeOptions.Choice;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A generated item that a person took over while its build was checked, before any pull request. */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkResumeVerifyIT extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;

    private void takenOver(String id) {
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertEquals("suspended", store.load(id).workflowStatus());
    }

    private WorkItemTransitions.Outcome resume(String id, Choice choice) {
        WorkResumePreview.Preview preview = previews.preview(id);
        return control.resume(id, "TEST-admin", new WorkItemControl.ResumeRequest(choice, preview.revision(), preview.binding(), "TEST-go on"));
    }

    private List<String> refusals(String id, Choice choice) {
        return previews.preview(id).choices().stream().filter(option -> option.choice() == choice).findFirst()
                .orElseThrow(() -> new AssertionError("Missing " + choice + " for " + id)).refusals();
    }

    @Test
    void goingBackToThePlanDropsTheRunningCheckAndKeepsItsTime() throws Exception {
        String id = building("autonomous", 231, 2);
        String build = last().runId();
        saga.on(ready(last(), "1".repeat(40), "TEST-first"));
        verifier.drain();
        RunCommand.VerifyWork running = verifies.getLast();
        takenOver(id);
        assertTrue(refusals(id, Choice.CONTINUE).contains("unsupported_resume_phase"), "its build is released");

        WorkItemTransitions.Outcome outcome = resume(id, Choice.BACK_TO_PLAN);
        assertEquals(200, outcome.status(), outcome.reason());
        WorkItemEvent waiting = store.load(id);
        assertState(waiting, "plan", "waiting_approval", "approval_required");
        assertNull(waiting.progress().execution());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", build));

        verifyResults.apply(passed(running));
        verifyResults.apply(passed(running));
        WorkItemEvent after = store.load(id);
        assertEquals(1, milestones(id, "LATE_VERIFY_RESULT"));
        assertEquals(waiting.progress().wallSeconds() + 1, after.progress().wallSeconds());
        assertEquals(waiting.gate(), after.gate());
        assertState(after, "plan", "waiting_approval", "approval_required");
    }

    @Test
    void startingOverFromAFailedCheckWritesTheSpecificationAgain() throws Exception {
        String id = building("three-runs", 232, 1);
        failVerify(id, "1".repeat(40), "TEST-first-try");
        WorkItemEvent old = store.load(id);
        takenOver(id);

        WorkItemTransitions.Outcome outcome = resume(id, Choice.START_OVER);
        assertEquals(200, outcome.status(), outcome.reason());
        WorkItemEvent fresh = store.load(id);
        assertState(fresh, "spec", "awaiting_input", "specification_to_write");
        assertEquals(old.generation() + 1, fresh.generation());
        assertNull(fresh.preparation());
        assertEquals(409, transitions.answer(old.gate().id(), old.gate().version(), "TEST-old", true, null, "TEST-admin").status());
    }

    /** From deliver on, the forge may already have the branch or the pull request. */
    @Test
    void anItemInDeliverStillHasNoRestart() throws Exception {
        String id = building("autonomous", 233, 1);
        passStep(id, "1".repeat(40), "TEST-only");
        assertEquals("deliver", store.load(id).phase());
        takenOver(id);
        for (Choice choice : List.of(Choice.BACK_TO_PLAN, Choice.START_OVER)) {
            assertTrue(refusals(id, choice).contains("resume_choice_not_supported"), choice.name());
            assertEquals(409, resume(id, choice).status());
        }
        assertEquals("suspended", store.load(id).workflowStatus());
    }
}
