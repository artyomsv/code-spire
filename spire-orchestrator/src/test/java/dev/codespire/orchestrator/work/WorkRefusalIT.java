package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunCharges;
import dev.codespire.orchestrator.factory.RunResultSaga;
import dev.codespire.orchestrator.factory.RunLaunch;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A push gate refusal inside a plan (artyomsv/code-spire#629): the refused step waits for Retry, Deliver accepted steps or
 * Stop, keeps the accepted work held until then, and every answer is checked against the held work under the item lock.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkRefusalIT extends WorkStepsFixture {
    @Test
    void retryFromBaseBindsARepeatedRefusalToTheNewAttempt() throws Exception {
        String id = building("autonomous", 223, 2);
        var first = last();
        var result = refused();
        saga.on(result);
        var gate = store.load(id).gate();
        retryRefusal(gate, 200, "phase_started");
        retryRefusal(gate, 200, "answer_already_applied");
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertNull(last().execution().startFromRunId());
        assertFalse(last().checkpointRequired());
        assertEquals(first.execution().baseCommit(), last().execution().baseCommit());
        assertNotEquals(first.runId(), last().runId());
        execute("UPDATE work_run_effect SET result_processed=false WHERE run_id=?", result.runId());
        bridge.recover();
        assertEquals(last().work().buildAttemptId(), store.load(id).progress().attemptId());
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", last().runId()));

        saga.on(refused());
        var again = store.load(id);
        assertState(again, "build", "waiting_approval", "push_gate_refused");
        assertNotEquals(gate.id(), again.gate().id());
        assertEquals(last().work().buildAttemptId(), again.gate().refusal().attemptId());
        assertEquals(0, again.steps().index());
        assertEquals(2, again.progress().runs());
        retryRefusal(gate, 409, "gate_binding_mismatch");
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(again, store.load(id));
    }

    @Test
    void retryFromAcceptedChainVerifiesContinuesAndReportsOmissions() throws Exception {
        String id = building("autonomous", 224, 3);
        var first = last();
        passStep(id, "1".repeat(40), "TEST-first");
        var result = refused();
        saga.on(result);
        var waiting = store.load(id);
        retryRefusal(waiting.gate(), 200, "phase_started");
        dispatcher.drain();
        var retry = last();
        assertEquals(3, heldCommands.size());
        assertEquals(waiting.steps(), store.load(id).steps());
        assertEquals(first.runId(), retry.execution().startFromRunId());
        assertEquals("1".repeat(40), retry.execution().startFromHead());
        assertTrue(retry.checkpointRequired());
        String prompt = retry.execution().prompt();
        for (String text : List.of("TEST-instruction-2", "TEST-first", "Exclude every blocked path", ".github/workflows/ci.yml",
                "Mandatory restrictions", "StepSummary.deviations")) assertTrue(prompt.contains(text), prompt);
        saga.on(result);
        assertEquals(0, count("SELECT count(*) FROM work_verify_effect WHERE run_id=?", result.runId()));
        saga.on(ready(retry, "2".repeat(40), "TEST-second").withStepSummary(
                new StepSummary(List.of("TEST-second"), List.of(), List.of("Skipped workflow edit"))));
        assertEquals("verify", store.load(id).phase());
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        dispatcher.drain();
        assertEquals(retry.runId(), last().execution().startFromRunId());
        assertTrue(last().execution().prompt().contains("TEST-instruction-3"));
        assertFalse(last().execution().prompt().contains("Exclude every blocked path"));
        passStep(id, "3".repeat(40), "TEST-third");
        var delivered = store.load(id);
        assertEquals("deliver", delivered.phase());
        assertEquals(4, delivered.progress().runs());
        assertEquals(3, delivered.progress().steps());
        String section = WorkPullRequestSteps.section(delivered, transitions.observe(delivered).artifacts(),
                summaries.list(id, delivered.generation()));
        assertTrue(section.contains("Skipped workflow edit"), section);
    }

    // Mole review of PR artyomsv/code-spire#633: a retry that leaves too few runs for the steps after it would spend the
    // last run and then lose the accepted steps it could have delivered.
    @Test
    void retryNeedsARunForEveryStepLeft() throws Exception {
        String id = building("three-runs", 251, 3);
        passStep(id, "1".repeat(40), "TEST-first");
        saga.on(refused());
        var waiting = store.load(id);
        assertEquals(2, waiting.progress().runs());
        given().get("/api/work-items/" + id).then().statusCode(200)
                .body("refusalDecision.actions", equalTo(List.of("deliver", "stop")))
                .body("refusalDecision.retryUnavailableReason", equalTo("retry_runs_short"));
        retryRefusal(waiting.gate(), 409, "retry_runs_short");
        assertEquals(waiting, store.load(id));
        deliverRefusal(waiting.gate(), 200, "phase_started");
    }

    // Mole review of PR artyomsv/code-spire#633: a lower step cap saved after the refusal would stop the plan at a later
    // step and release the accepted work, so Retry needs a step for every step left, as it needs a run.
    @Test
    void retryNeedsAStepForEveryStepLeft() throws Exception {
        String id = building("autonomous", 253, 3);
        passStep(id, "1".repeat(40), "TEST-first");
        saga.on(refused());
        var waiting = store.load(id);
        relimit("autonomous", new WorkPolicyLimits(3600, 5, 2, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**")));
        retryRefusal(waiting.gate(), 409, "refusal_rebound_requires_new_decision");
        var reopened = store.load(id);
        given().get("/api/work-items/" + id).then().statusCode(200)
                .body("refusalDecision.actions", equalTo(List.of("deliver", "stop")))
                .body("refusalDecision.retryUnavailableReason", equalTo("retry_steps_short"));
        retryRefusal(reopened.gate(), 409, "retry_steps_short");
        assertEquals(reopened, store.load(id));
        deliverRefusal(reopened.gate(), 200, "phase_started");
    }

    // Protected paths saved after the refusal open every later build prompt, so Retry checks the prompts still fit.
    @Test
    void retryChecksThePromptsLeftUnderTheCurrentPolicy() throws Exception {
        String id = building("autonomous", 254, 2);
        passStep(id, "1".repeat(40), "TEST-first");
        saga.on(refused());
        var waiting = store.load(id);
        Set<String> paths = new java.util.HashSet<>();
        for (int n = 0; n < 70; n++) paths.add("TEST-protected-" + n + "/" + "x".repeat(1000) + "/**");
        relimit("autonomous", new WorkPolicyLimits(3600, 5, 20, 7200, 2_000_000, 40, paths));
        retryRefusal(waiting.gate(), 409, "refusal_rebound_requires_new_decision");
        var reopened = store.load(id);
        retryRefusal(reopened.gate(), 409, "retry_prompt_too_long");
        assertEquals(reopened, store.load(id));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id), "the accepted step stays held");
        deliverRefusal(reopened.gate(), 200, "phase_started");
    }

    @Test
    void refusalPreviewDetectsAnItemRevisionAlone() throws Exception {
        String id = building("autonomous", 252, 2);
        passStep(id, "1".repeat(40), "TEST-first");
        saga.on(refused());
        WorkItemEvent waiting = store.load(id);
        transitions.underLock(id, this::observeUnchangedPolicy);
        int revision = store.history(id).size();
        given().queryParam("item", id).get("/api/approvals").then().statusCode(200)
                .body("[0].freshness.changes", equalTo(List.of("refusal_binding_changed")));
        assertEquals(revision, store.history(id).size());
        retryRefusal(waiting.gate(), 409, "refusal_rebound_requires_new_decision");
    }

    private WorkItemTransitions.Outcome observeUnchangedPolicy(Connection c, List<EventEnvelope> history, WorkItemEvent item)
            throws java.sql.SQLException, java.io.IOException {
        store.appendDecision(c, history, item.withMilestone("POLICY_OBSERVED"), "TEST-observe");
        return new WorkItemTransitions.Outcome(200, item.reason(), item);
    }

    // The refusal does not expire, so a policy save after it opened must not leave Retry and Deliver refused for good.
    @Test
    void aSaveAfterTheRefusalOpensTheSameDecisionAgain() throws Exception {
        String id = building("autonomous", 252, 2);
        passStep(id, "1".repeat(40), "TEST-first");
        saga.on(refused());
        var waiting = store.load(id);
        twoRunsProfile();
        retryRefusal(waiting.gate(), 409, "refusal_rebound_requires_new_decision");
        var reopened = store.load(id);
        assertState(reopened, "build", "waiting_approval", "push_gate_refused");
        assertNotEquals(waiting.gate().id(), reopened.gate().id());
        assertEquals(waiting.gate().refusal(), reopened.gate().refusal());
        assertNull(reopened.gate().expiresAt());
        assertNotEquals(waiting.gate().policyRevision(), reopened.gate().policyRevision());
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id), "the accepted step stays held");
        retryRefusal(waiting.gate(), 409, "gate_binding_mismatch");
        retryRefusal(reopened.gate(), 200, "phase_started");
    }

    @Test
    void lostChainBlocksTheApiAndIsCheckedAgainAtDispatch() throws Exception {
        String id = building("autonomous", 225, 2);
        var first = last();
        passStep(id, "1".repeat(40), "TEST-first");
        saga.on(refused());
        var waiting = store.load(id);
        execute("UPDATE factory_run SET checkpoint_head=NULL WHERE run_id=?", first.runId());
        given().get("/api/work-items/" + id).then().statusCode(200)
                .body("refusalDecision.actions", equalTo(List.of("stop")))
                .body("refusalDecision.retryUnavailableReason", equalTo("step_checkpoint_lost"));
        retryRefusal(waiting.gate(), 409, "step_checkpoint_lost");
        deliverRefusal(waiting.gate(), 409, "step_checkpoint_lost");
        assertEquals(waiting, store.load(id));
        executeWith("UPDATE factory_run SET checkpoint_head=? WHERE run_id=?", "1".repeat(40), first.runId());
        retryRefusal(waiting.gate(), 200, "phase_started");
        execute("UPDATE factory_run SET checkpoint_head=NULL WHERE run_id=?", first.runId());
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals("step_checkpoint_lost", store.load(id).reason());
    }
}
