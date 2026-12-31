package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The plan decision of a generated item (artyomsv/code-spire#629): a step that names a protected path waits for a person
 * even under an automatic policy, and the decision shows the build runs left against the steps.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkPlanReviewIT extends WorkPlanRunFixture {

    @ParameterizedTest
    @ValueSource(strings = {"plan-approve", "autonomous"})
    void staleWrittenPlanCannotRegister(String profile) throws Exception {
        String id = planRunning(profile, 153);
        String text = plan(2);
        if ("autonomous".equals(profile)) text = text.replace("TEST-instruction-2", "Edit Jenkinsfile.");
        saga.on(artifact(dispatched(), text));
        WorkItemEvent waiting = store.load(id);
        assertState(waiting, "plan", "waiting_approval", "plan_written");
        assertEquals(waiting.draft().plan().sha256(), waiting.gate().artifact());
        assertStaleApprovalStops(id, "plan");
        assertEquals(0, milestones(id, "DRAFT_REGISTERED"));
    }

    @Test
    void autoWaitsForProtectedWorkAndRechecksTheRevision() throws Exception {
        String id = planRunning("autonomous", 151);
        var command = dispatched();
        String path = ".github/workflows/ci.yml";
        saga.on(artifact(command, plan(2).replace("TEST-instruction-2", "Edit `" + path + "`.")));

        assertState(store.load(id), "plan", "waiting_approval", "plan_written");
        assertNull(store.load(id).preparation());
        assertEquals(List.of(new PlanReview.Finding(2, path)), draftResource.read(id).plan().review().findings());
        assertTrue(effects.dispatch(WorkSourceEffects.draftId(command.draft().attemptId())));
        assertTrue(planComment(151).contains("Step 2 — " + path));

        assertEquals(200, revise(id, "Move the workflow change to operator actions").getStatus());
        draftSweep.sweep();
        ObjectNode revised = (ObjectNode) mapper.readTree(plan(4));
        revised.putArray("operatorActions").add("Edit " + path);
        saga.on(artifact(dispatched(), revised.toString()));
        assertState(store.load(id), "build", "active", "phase_started");
        assertEquals(1, milestones(id, "DRAFT_REGISTERED"));
    }

    @Test
    void theLastFiveRunsAreVisibleAtThePlanDecision() throws Exception {
        String id = planRunning("plan-approve", 152);
        var command = dispatched();
        saga.on(artifact(command, plan(5)));
        assertEquals(new PlanReview(5, 5, true, List.of()), draftResource.read(id).plan().review());
        assertTrue(effects.dispatch(WorkSourceEffects.draftId(command.draft().attemptId())));
        String comment = planComment(152);
        assertTrue(comment.contains("Executable steps: 5 · Remaining build runs: 5"), comment);
        assertTrue(comment.contains("No retry will be available"), comment);
    }
}
