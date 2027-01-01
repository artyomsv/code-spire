package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.TestCheckTools;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The images of the checks of a plan that the factory wrote: its registration and its restart bind them. */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkPlanToolsIT extends WorkPlanRunFixture {

    private static final String GONE = "verify_tools:1:tool_unknown:jdk21";

    @Inject
    WorkItemControl control;

    @Inject
    WorkResumePreview previews;

    @BeforeEach
    void setupWithTools() {
        TestCheckTools.install();
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                CHECKS, null, BuildDefaults.GENERATED, null, List.of(List.of("jdk21"))), "TEST-spec-admin");
    }

    private String planToApprove(int number) throws Exception {
        String id = planRunning("plan-approve", number);
        saga.on(artifact(dispatched(), plan(1)));
        return id;
    }

    @Test
    void theApprovedPlanAndItsRestartBindTheImages() throws Exception {
        String id = planToApprove(154);
        assertEquals(200, answer(id, true, null).status());
        dispatcher.drain();
        WorkPreparation registered = store.load(id).preparation();
        assertEquals(List.of(TestCheckTools.JDK_21), registered.checkImages());
        assertEquals(registered.binding(), heldCommands.getLast().work().preparationBinding());

        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemTransitions.Outcome resumed = control.resume(id, "TEST-admin", new WorkItemControl.ResumeRequest(
                ResumeOptions.Choice.BACK_TO_PLAN, preview.revision(), preview.binding(), "TEST-rebuild"));

        assertEquals(200, resumed.status(), resumed.reason());
        WorkPreparation again = store.load(id).preparation();
        assertEquals(List.of(TestCheckTools.JDK_21), again.checkImages());
        assertEquals(again.binding(), store.load(id).gate().artifact());
    }

    /** Nothing is bound before the approval, so the decision shows what the build setup has. */
    @Test
    void thePlanDecisionShowsTheToolsOfEachCheck() throws Exception {
        String id = planToApprove(187);

        assertNull(store.load(id).preparation());
        WorkDraftResource.View shown = draftResource.read(id);
        assertEquals(List.of(new WorkDraftResource.Check("TEST-check", List.of("jdk21"))), shown.checks());
        assertEquals(Map.of("jdk21", "TEST JDK 21"), shown.toolNames());
        assertNull(shown.toolsRefusal());
    }

    /** An approval of it starts no build ({@link #aToolThatIsGoneAtTheApprovalStartsNoBuild}), so the decision says it before. */
    @Test
    void thePlanDecisionSaysThatAToolIsGone() throws Exception {
        String id = planToApprove(188);
        TestCheckTools.installWithoutTools();

        WorkDraftResource.View shown = draftResource.read(id);

        assertEquals(GONE, shown.toolsRefusal());
        assertEquals(Map.of(), shown.toolNames());
    }

    /** The restart would bind the setup again, and the setup has no image any more. */
    @Test
    void aToolThatIsGoneRefusesBackToPlan() throws Exception {
        String id = planToApprove(156);
        assertEquals(200, answer(id, true, null).status());
        dispatcher.drain();
        control.suspend(id, "tracker", "TEST-takeover", "900123", null);
        TestCheckTools.installWithoutTools();

        WorkResumePreview.Preview preview = previews.preview(id);
        ResumeOptions.Option back = preview.choices().stream()
                .filter(option -> option.choice() == ResumeOptions.Choice.BACK_TO_PLAN).findFirst().orElseThrow();
        WorkItemTransitions.Outcome resumed = control.resume(id, "TEST-admin", new WorkItemControl.ResumeRequest(
                ResumeOptions.Choice.BACK_TO_PLAN, preview.revision(), preview.binding(), "TEST-rebuild"));

        assertEquals(List.of(GONE), back.refusals());
        assertEquals(409, resumed.status());
        assertEquals(GONE, resumed.reason());
        assertEquals("suspended", store.load(id).workflowStatus());
    }

    /** A specification whose build is refused would be paid for nothing. */
    @Test
    void noSpecificationIsBoughtWithAToolThatIsGone() throws Exception {
        String id = admit("plan-approve", 157);
        TestCheckTools.installWithoutTools();

        assertEquals(GONE, draftSweep.start(id));

        assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
        assertTrue(draftRuns.isEmpty());
    }

    /** The release changed between the plan and its approval. */
    @Test
    void aToolThatIsGoneAtTheApprovalStartsNoBuild() throws Exception {
        String id = planToApprove(155);
        TestCheckTools.installWithoutTools();

        answer(id, true, null);

        assertState(store.load(id), "plan", "awaiting_input", GONE);
        assertNull(store.load(id).preparation());
    }
}
