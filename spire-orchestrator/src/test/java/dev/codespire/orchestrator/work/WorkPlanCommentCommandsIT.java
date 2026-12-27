package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkPreparation;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The commands under a written plan's comment, and what a comment that waited too long says (artyomsv/code-spire#621). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkPlanCommentCommandsIT extends WorkPlanRunFixture {

    @Test
    void thePlanCommentHoldsTheCommandsOfItsDecision() throws Exception {
        String id = planRunning("plan-approve", 161);
        RunCommand.ExecuteWorkDraftRun command = dispatched();
        String text = plan(2);
        saga.on(artifact(command, text));
        WorkGate gate = store.load(id).gate();

        assertTrue(effects.dispatch(WorkSourceEffects.draftId(command.draft().attemptId())));

        String values = " " + gate.id() + " " + gate.generation() + " " + WorkPreparation.digest(text);
        String posted = planComment(161);
        assertTrue(posted.contains("```\n/approve" + values + "\n```"), posted);
        assertTrue(posted.contains("```\n/reject" + values + "\n```"), posted);
    }

    @Test
    void aPlanCommentSentAfterTheAnswerOffersNoCommand() throws Exception {
        String id = planRunning("plan-approve", 162);
        RunCommand.ExecuteWorkDraftRun command = dispatched();
        saga.on(artifact(command, plan(2)));
        WorkGate gate = store.load(id).gate();
        assertEquals(200, answer(id, false, "TEST-rejected").status());

        assertTrue(effects.dispatch(WorkSourceEffects.draftId(command.draft().attemptId())));

        String posted = planComment(162);
        assertTrue(posted.contains("> 1. TEST-step-1"), posted);
        assertFalse(posted.contains(gate.id().toString()), posted);
        assertFalse(posted.contains("/approve"), posted);
        assertFalse(posted.contains("/reject"), posted);
        assertEquals("stopped", store.load(id).workflowStatus());
    }
}
