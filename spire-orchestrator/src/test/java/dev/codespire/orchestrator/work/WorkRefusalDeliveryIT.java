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
 * Deliver accepted steps and Stop after a push gate refusal (artyomsv/code-spire#629): only the accepted prefix is
 * published, once, from the held chain, and Stop alone releases it.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkRefusalDeliveryIT extends WorkStepsFixture {
    @Test
    void finalBuildRefusalSurvivesInboxRecoveryAndOnlyStopReleasesTheChain() throws Exception {
        String id = building("autonomous", 221, 5);
        for (int n = 1; n <= 4; n++) passStep(id, Integer.toString(n).repeat(40), "TEST-decision-" + n);
        WorkItemEvent before = store.load(id);
        String chain = before.steps().chainRun().orElseThrow().execution().runId();
        assertEquals("awaiting_delivery", runs.find(chain).orElseThrow().status());
        RunResult.RunFinished result = refused();
        runs.apply(result);
        charges.record(result);
        assertTrue(bridge.record(result));
        bridge.recover();

        WorkItemEvent waiting = store.load(id);
        assertState(waiting, "build", "waiting_approval", "push_gate_refused");
        assertEquals("push_gate_refused", runs.find(result.runId()).orElseThrow().status());
        assertEquals(before.steps(), waiting.steps());
        assertEquals(4, waiting.steps().index());
        assertEquals(4, summaries.list(id, waiting.generation()).size());
        assertEquals(5, waiting.progress().runs());
        assertEquals(before.progress().calls() + 1, waiting.progress().calls());
        assertNull(waiting.progress().execution());
        WorkGate gate = waiting.gate();
        assertNull(gate.expiresAt());
        assertEquals(new WorkGate.Refusal(before.progress().attemptId(), result.runId(), 5, result.blocked()), gate.refusal());
        given().get("/api/work-items/" + id).then().statusCode(200)
                .body("refusalDecision.acceptedSteps", equalTo(List.of(1, 2, 3, 4)))
                .body("refusalDecision.remainingBuildRuns", equalTo(0))
                .body("refusalDecision.actions", equalTo(List.of("deliver", "stop")))
                .body("refusalDecision.retryUnavailableReason", equalTo("policy_cap_reached"));
        retryRefusal(gate, 409, "policy_cap_reached");

        // Crash after committing the gate and before acknowledging the terminal inbox row.
        int revision = store.history(id).size();
        execute("UPDATE work_run_effect SET result_processed=false WHERE run_id=?", result.runId());
        bridge.recover();
        saga.on(result);
        transitions.expire(gate.id());
        expiry.sweep();
        dispatcher.drain();
        assertEquals(409, answer(id, true).status());
        assertEquals(409, answer(id, false).status());
        assertEquals(409, transitions.resume(id, revision, false).status());
        assertEquals(409, transitions.resume(id, revision, true).status());
        UUID attempt = gate.refusal().attemptId();
        assertEquals(409, refusals.stop(new WorkRefusalAnswers.Resolution(gate.id(), gate.version(),
                gate.generation() + 1, attempt, "TEST-old", "TEST-admin", null)).status());
        assertEquals(409, refusals.stop(new WorkRefusalAnswers.Resolution(gate.id(), gate.version(),
                gate.generation(), UUID.randomUUID(), "TEST-old", "TEST-admin", null)).status());
        assertEquals(revision, store.history(id).size());
        assertEquals(waiting, store.load(id));
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", result.runId()));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        assertEquals(0, count("SELECT count(*) FROM work_verify_effect WHERE run_id=?", result.runId()));

        var stop = new WorkRefusalAnswers.Resolution(gate.id(), gate.version(), gate.generation(), attempt, "TEST-stop", "TEST-admin", null);
        assertEquals(200, refusals.stop(stop).status());
        assertEquals("answer_already_applied", refusals.stop(stop).reason());
        saga.on(result);
        assertState(store.load(id), "build", "stopped", "refusal_stopped_by_operator");
        assertEquals(revision + 1, store.history(id).size());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", chain));
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
        assertEquals(5, heldCommands.size());
    }

    @Test
    void fifthRefusedBuildCanPublishOnlyTheFirstFourOnce() throws Exception {
        String id = building("autonomous", 241, 5);
        for (int n = 1; n <= 4; n++) passStep(id, Integer.toString(n).repeat(40), "TEST-decision-" + n);
        var result = refused();
        saga.on(result);
        var waiting = store.load(id);
        var gate = waiting.gate();
        var accepted = waiting.steps().chainRun().orElseThrow().execution();
        var held = runs.find(accepted.runId()).orElseThrow();
        assertEquals("awaiting_delivery", held.status());
        assertEquals("4".repeat(40), accepted.head());
        retryRefusal(gate, 409, "policy_cap_reached");
        deliverRefusal(gate, 200, "phase_started");
        deliverRefusal(gate, 200, "answer_already_applied");
        var conflict = new WorkGateResource.RefusalAnswer(gate.version(), gate.generation(), gate.refusal().attemptId(), "TEST-deliver", null);
        for (String action : List.of("retry", "stop"))
            given().contentType("application/json").body(conflict).post("/api/approvals/" + gate.id() + "/" + action + "-refusal")
                    .then().statusCode(409);
        saga.on(result);
        var delivering = store.load(id);
        assertEquals("deliver", delivering.phase());
        assertEquals(accepted, delivering.progress().execution());
        assertEquals(waiting.preparation(), delivering.preparation());
        assertEquals(waiting.steps(), delivering.steps());
        assertEquals(gate.refusal(), delivering.gate().refusal());
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", held.runId()));

        var permits = capturePermits();
        String pulls = "/repos/" + scope + "/pulls";
        forge.stubFor(get(urlPathEqualTo(pulls)).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo(pulls)).willReturn(okJson(
                "{\"number\":901,\"html_url\":\"https://example.invalid/TEST-pull/901\",\"draft\":false}")));
        UUID attempt = delivering.progress().attemptId();
        delivery.advance(attempt);
        assertEquals(held.runId(), permits.getFirst().runId());
        assertEquals(accepted.head(), permits.getFirst().permit().head());
        saga.on(new RunResult.RunFinished(held.runId(), "refs/heads/" + held.branch(), List.of("TEST-task.txt"),
                List.of(), Map.of("INPUT", 1L), false, List.of()));
        delivery.advance(attempt);
        saga.on(result);
        delivery.advance(attempt);
        dispatcher.drain();
        forge.verify(1, postRequestedFor(urlPathEqualTo(pulls)));
        var request = postRequestedFor(urlPathEqualTo(pulls)).withRequestBody(containing(accepted.head()))
                .withRequestBody(containing("Refused step 5")).withRequestBody(containing("TEST-step-5"))
                .withRequestBody(containing("MODIFIED .github/workflows/ci.yml"));
        for (int n = 1; n <= 4; n++) request.withRequestBody(containing(n + ". TEST-step-" + n))
                .withRequestBody(containing("TEST-decision-" + n));
        forge.verify(1, request);
        assertNotNull(store.load(id).progress().execution().pullRequest());
        assertEquals(1, permits.size());
        assertEquals(5, heldCommands.size());
        assertEquals(4, verifies.size());
        assertEquals(4, store.load(id).steps().index());
        assertEquals(5, store.load(id).progress().runs());
    }

    @Test
    void emptyPrefixCannotBePublished() throws Exception {
        String id = building("autonomous", 242, 2);
        saga.on(new RunResult.RunWorkReady(last().runId(), last().work(), store.load(id).preparation().baseCommit(),
                List.of(), Map.of("INPUT", 1L), 9).withEmpty(true));
        dispatcher.drain();
        saga.on(refused());
        var waiting = store.load(id);
        assertTrue(waiting.steps().previous().orElseThrow().empty());
        deliverRefusal(waiting.gate(), 409, "no_accepted_changes");
        assertEquals(waiting, store.load(id));
    }

    @Test
    void earlyRefusalUsesTheEmptyStepsBundleAndTheEarlierAcceptance() throws Exception {
        String id = building("autonomous", 243, 4);
        String head = "1".repeat(40);
        saga.on(ready(last(), head, "TEST-changed"));
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), "no_checks_declared"));
        var gate = store.load(id).gate();
        assertEquals(200, acceptances.acceptUnverified(new WorkVerifyAcceptances.AcceptUnverified(gate.id(), gate.version(),
                "TEST-accept", "TEST-no checks declared", "TEST-spec-admin")).status());
        dispatcher.drain();
        var empty = last();
        saga.on(ready(empty, head, "TEST-empty"));
        dispatcher.drain();
        saga.on(refused());
        var waiting = store.load(id);
        var first = waiting.steps().lastNonEmpty().orElseThrow().execution();
        assertFalse(WorkStepsResource.partiallyDelivered(store.history(id), waiting), "an open refusal is not a delivery yet");
        deliverRefusal(waiting.gate(), 200, "phase_started");
        var item = store.load(id);
        assertTrue(WorkStepsResource.partiallyDelivered(store.history(id), item), "steps 3 and 4 show refused and omitted");
        var execution = item.progress().execution();
        assertEquals(empty.runId(), execution.runId());
        assertEquals(empty.work(), execution.build());
        assertEquals(first.verification(), execution.verification());
        assertNotNull(first.acceptance());
        assertEquals(first.acceptance(), execution.acceptance());
        String section = WorkPullRequestSteps.section(item, transitions.observe(item).artifacts(), summaries.list(id, item.generation()));
        assertTrue(section.contains("2. TEST-step-2 (empty)"), section);
        assertTrue(section.contains("Refused step 3"), section);
        assertTrue(section.contains("Unbuilt steps"), section);
        assertTrue(section.contains("4. TEST-step-4"), section);
        String fix = WorkStepAssembly.landFixPrompt(transitions.observe(item).artifacts(), item.steps());
        assertTrue(fix.contains("TEST-step-2"), fix);
        assertFalse(fix.contains("TEST-step-3"), fix);
        assertFalse(fix.contains("TEST-step-4"), fix);
        var permits = capturePermits();
        delivery.advance(item.progress().attemptId());
        assertEquals(empty.runId(), permits.getFirst().runId());
        assertEquals(head, permits.getFirst().permit().head());
        assertEquals(3, heldCommands.size());
    }

    @Test
    void losingTheCheckpointAfterTheDecisionBlocksPublication() throws Exception {
        String id = building("autonomous", 244, 2);
        var first = last();
        passStep(id, "1".repeat(40), "TEST-first");
        saga.on(refused());
        deliverRefusal(store.load(id).gate(), 200, "phase_started");
        execute("UPDATE factory_run SET checkpoint_head=NULL WHERE run_id=?", first.runId());
        var permits = capturePermits();
        delivery.advance(store.load(id).progress().attemptId());
        assertTrue(permits.isEmpty());
        assertState(store.load(id), "deliver", "stopped", "verified_checkpoint_not_observed");
    }

    @Test
    void firstStepRefusalWaitsWithoutAnyCheckpoint() throws Exception {
        String id = building("autonomous", 222, 2);
        long calls = store.load(id).progress().calls();
        RunResult.RunFinished result = refused();
        saga.on(result);
        saga.on(result);
        WorkItemEvent waiting = store.load(id);
        assertState(waiting, "build", "waiting_approval", "push_gate_refused");
        assertEquals(calls + 1, waiting.progress().calls());
        assertEquals(1, waiting.gate().refusal().step());
        assertTrue(waiting.steps().chainRun().isEmpty());
        given().get("/api/work-items/" + id).then().statusCode(200)
                .body("gate.refusal.blocked[0].path", equalTo(".github/workflows/ci.yml"))
                .body("gate.refusal.blocked[0].kind", equalTo("MODIFIED"))
                .body("refusalDecision.remainingBuildRuns", equalTo(4))
                .body("refusalDecision.actions", equalTo(List.of("retry", "stop")))
                .body("refusalDecision.deliveryUnavailableReason", equalTo("no_accepted_changes"));
        deliverRefusal(waiting.gate(), 409, "no_accepted_changes");
        assertEquals(0, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=?", id));
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));

        WorkGate gate = waiting.gate();
        var stop = new WorkGateResource.RefusalAnswer(gate.version(), gate.generation(), gate.refusal().attemptId(), "TEST-stop", null);
        String endpoint = "/api/approvals/" + gate.id() + "/stop-refusal";
        given().contentType("application/json").body(stop).post(endpoint).then().statusCode(200);
        assertEquals(200, transitions.resume(id, store.history(id).size(), true).status());
        dispatcher.drain();
        WorkItemEvent newer = store.load(id);
        assertState(newer, "build", "active", "phase_started");
        assertNotEquals(result.runId(), last().runId());
        given().contentType("application/json").body(stop).post(endpoint).then().statusCode(409);
        execute("UPDATE work_run_effect SET result_processed=false WHERE run_id=?", result.runId());
        bridge.recover();
        assertEquals(newer, store.load(id));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", last().runId()));
    }
}
