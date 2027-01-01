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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The images of the checks of a plan that the factory wrote: its registration and its restart bind them. */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkPlanToolsIT extends WorkPlanRunFixture {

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

    /** The release changed between the plan and its approval. */
    @Test
    void aToolThatIsGoneAtTheApprovalStartsNoBuild() throws Exception {
        String id = planToApprove(155);
        TestCheckTools.installWithoutTools();

        answer(id, true, null);

        assertState(store.load(id), "plan", "awaiting_input", "verify_tools:1:tool_unknown:jdk21");
        assertNull(store.load(id).preparation());
    }
}
