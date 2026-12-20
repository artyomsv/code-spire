package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-verify-admin", roles = "spire-admin")
class WorkVerifyGateEvidenceIT extends WorkPreparedFixture {
    @Inject RunResultSaga saga;

    private WorkItemEvent open() throws Exception {
        return open(false);
    }

    private WorkItemEvent open(boolean failedChecks) throws Exception {
        String id = admit("autonomous", 91);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40),
                List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        verifier.drain();
        verifyResults.apply(failedChecks ? failed(verifies.getLast()) : unverified(verifies.getLast(), "tool_missing"));
        WorkItemEvent item = store.load(id);
        assertEquals(failedChecks ? "verify_failed" : "verify_unverified", item.reason());
        assertEquals("waiting_approval", item.workflowStatus());
        return item;
    }

    private void append(WorkItemEvent item) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                store.appendDecision(c, store.history(item.workItemId()), item, "TEST-observation");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private ValidatableResponse accept(WorkGate gate) {
        return given().contentType("application/json")
                .body(new WorkGateResource.Acceptance(gate.version(), "TEST-accept", "TEST-reviewed"))
                .post("/api/approvals/" + gate.id() + "/accept-unverified").then();
    }

    private void refused(WorkItemEvent changed) throws Exception {
        String id = changed.workItemId();
        append(changed.withMilestone("POLICY_OBSERVED"));
        accept(changed.gate()).statusCode(409).body("reason", is("item_changed_requires_new_decision"));
        WorkItemEvent stopped = store.load(id);
        assertEquals("item_changed_requires_new_decision", stopped.reason());
        assertEquals("SUPERSEDED", stopped.gate().state());
        assertEquals("stopped", stopped.workflowStatus());
        assertEquals(changed.progress().execution(), stopped.progress().execution());
        assertNull(stopped.progress().execution().acceptance());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
        assertEquals(1, runCount(id));
    }

    private void changedExecution(WorkItemEvent item, WorkExecution execution) throws Exception {
        refused(WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "TEST-execution",
                item.gate(), item.progress().withExecution(execution)));
    }

    @Test
    void anotherVerifyAttemptOnTheSameBuildRequiresANewDecision() throws Exception {
        WorkItemEvent item = open();
        WorkExecution execution = item.progress().execution();
        WorkVerification result = execution.verification();
        changedExecution(item, execution.verified(new WorkVerification(UUID.randomUUID(), result.head(),
                result.outcome(), result.reason(), result.checks())));
    }

    @Test
    void changedResultOfTheSameAttemptRequiresANewDecision() throws Exception {
        WorkItemEvent item = open();
        WorkExecution execution = item.progress().execution();
        changedExecution(item, execution.verified(new WorkVerification(execution.verificationAttempt(), execution.head(),
                WorkVerification.Outcome.UNVERIFIED, "timed_out", List.of())));
    }

    @Test
    void aDifferentBuildCannotInheritTheDecision() throws Exception {
        WorkItemEvent item = open();
        WorkExecution execution = item.progress().execution();
        changedExecution(item, new WorkExecution("TEST-other-run", execution.build(), execution.head(),
                execution.verificationAttempt(), execution.verification(), null, null));
    }

    @Test
    void changedHeadCannotInheritTheDecision() throws Exception {
        WorkItemEvent item = open();
        WorkExecution execution = item.progress().execution();
        WorkVerification result = new WorkVerification(execution.verificationAttempt(), "c".repeat(40),
                WorkVerification.Outcome.UNVERIFIED, "tool_missing", List.of());
        changedExecution(item, new WorkExecution(execution.runId(), execution.build(), result.head(),
                result.attemptId(), result, null, null));
    }

    @Test
    void changedStepCannotInheritTheDecision() throws Exception {
        refused(open().stepped(WorkSteps.of(2)));
    }

    @Test
    void aPermissionGateCannotReplaceTheResultQuestion() throws Exception {
        WorkItemEvent item = open();
        refused(WorkItemLifecycle.state(item, item.workflowStatus(), "approval_required", "TEST-purpose",
                item.gate(), item.progress()));
    }

    @Test
    void concurrentStaleAnswersAfterAnAuthorityScanCreateOneReplacement() throws Exception {
        WorkItemEvent item = open();
        String id = item.workItemId();
        WorkGate gate = item.gate();
        allowAnotherActor();
        var live = sources.get(source).orElseThrow();
        assertEquals(id, intake.reconcile(live, item.issue(), null, "TEST-authority-scan"));
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        Callable<String> stale = () -> {
            var outcome = transitions.answer(gate.id(), gate.version(), "TEST-retry", true, null, "TEST-admin");
            assertEquals(409, outcome.status());
            return outcome.reason();
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var answers = executor.invokeAll(List.of(stale, stale));
            assertEquals(java.util.Set.of("authority_changed_requires_new_decision", "gate_changed"),
                    java.util.Set.of(answers.getFirst().get(), answers.getLast().get()));
        }
        WorkItemEvent fresh = store.load(id);
        assertEquals(WorkItemTransitions.authority(live), fresh.gate().authority());
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id));
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='SUPERSEDED'", id));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        assertEquals(item.progress(), fresh.progress());
        accept(fresh.gate()).statusCode(200);
        assertEquals("deliver", store.load(id).phase());
        assertEquals(1, runCount(id));
    }

    @Test
    void failedChecksStillRequireRetryOrStopOnTheNewGate() throws Exception {
        WorkItemEvent item = open(true);
        saveCeiling("autonomous");
        WorkGate old = item.gate();
        var refused = transitions.answer(old.id(), old.version(), "TEST-retry", true, null, "TEST-admin");
        assertEquals(409, refused.status());
        assertEquals("policy_changed_requires_new_decision", refused.reason());
        WorkGate fresh = refused.item().gate();
        assertNotEquals(old.id(), fresh.id());
        accept(fresh).statusCode(409).body("reason", is("accept_requires_unverified_result"));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", item.workItemId()));
        assertEquals(200, transitions.answer(fresh.id(), fresh.version(), "TEST-stop", false, null, "TEST-admin").status());
        assertEquals("verify_stopped_by_operator", store.load(item.workItemId()).reason());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", item.workItemId()));
    }

    private void noReplacement(WorkItemEvent item, String reason) throws Exception {
        accept(item.gate()).statusCode(409).body("reason", is(reason));
        String id = item.workItemId();
        WorkItemEvent refused = store.load(id);
        assertEquals(reason, refused.reason());
        assertEquals("SUPERSEDED", refused.gate().state());
        assertNull(refused.progress().execution().acceptance());
        assertEquals(0, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id));
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    @Test
    void expiryTakesPriorityOverAReauthorizablePolicyChange() throws Exception {
        WorkItemEvent item = open();
        saveCeiling("autonomous");
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { return item.gate().expiresAt(); }
        }, WorkClock.class);
        accept(item.gate()).statusCode(409).body("reason", is("gate_expired"));
        assertEquals("EXPIRED", store.load(item.workItemId()).gate().state());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", item.workItemId()));
    }

    @Test
    void newLabelApplicationRequiresAFreshDecisionBeforeRetry() throws Exception {
        WorkItemEvent item = open();
        var event = mapper.createObjectNode().put("id", 555).put("event", "labeled").put("created_at", "2026-09-15T00:00:00Z");
        event.putObject("label").put("name", "TEST-autonomous");
        event.putObject("actor").put("id", 900123);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/91/timeline?per_page=100&page=1"))
                .willReturn(okJson(mapper.createArrayNode().add(event).toString())));
        accept(item.gate()).statusCode(409).body("reason", is("labels_changed_requires_new_decision"));
        WorkItemEvent fresh = store.load(item.workItemId());
        assertNotEquals(item.policy().applied(), fresh.policy().applied());
        assertEquals(item.progress(), fresh.progress());
        WorkGate gate = fresh.gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry", true, null, "TEST-admin").status());
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(item.progress().execution().runId(), heldCommands.getLast().execution().startFromRunId());
    }

    @Test
    void verifyOffForbidsReplacement() throws Exception {
        WorkItemEvent item = open();
        saveCeiling("suggest");
        noReplacement(item, "policy_changed_requires_new_decision");
        assertEquals("stopped", store.load(item.workItemId()).workflowStatus());
    }

    @Test
    void revokedLabelApplierForbidsReplacement() throws Exception {
        WorkItemEvent item = open();
        administration.removeActor(source, "900123", item.authority().sourceRevision());
        noReplacement(item, "authority_changed_requires_new_decision");
    }

    @Test
    void changedArtifactTakesPriorityOverPolicyAndForbidsReplacement() throws Exception {
        WorkItemEvent item = open();
        saveCeiling("autonomous");
        stubArtifact(71, 57001, "TEST-edited");
        noReplacement(item, "artifacts_changed_requires_new_decision");
        assertEquals("awaiting_input", store.load(item.workItemId()).workflowStatus());
    }

    @Test
    void changedGenerationCannotReuseAHeldRun() throws Exception {
        WorkItemEvent item = open();
        append(item.readmit().decision(item.policyRevision(), item.authority(), item.policy(), item.phase(),
                item.workflowStatus(), item.reason(), "TEST-generation", item.gate(), item.progress()));
        noReplacement(item, "generation_changed_requires_new_decision");
    }

    @Test
    void policyConflictCannotHideStepDrift() throws Exception {
        WorkItemEvent item = open();
        saveCeiling("autonomous");
        append(item.stepped(WorkSteps.of(2)).withMilestone("POLICY_OBSERVED"));
        noReplacement(item, "policy_changed_requires_new_decision");
    }

    @Test
    void changedFactoryCheckpointForbidsReplacement() throws Exception {
        WorkItemEvent item = open();
        saveCeiling("autonomous");
        executeWith("UPDATE factory_run SET checkpoint_head=? WHERE run_id=?", "c".repeat(40), item.progress().execution().runId());
        noReplacement(item, "policy_changed_requires_new_decision");
    }

    @Test
    void differentRecordedOutcomePreventsReopening() throws Exception {
        WorkItemEvent item = open();
        saveCeiling("autonomous");
        executeWith("UPDATE work_verify_effect SET outcome='FAILED' WHERE attempt_id=?", item.progress().attemptId());
        noReplacement(item, "policy_changed_requires_new_decision");
    }

    @Test
    void alreadyCancelledBuildIsNeverRevived() throws Exception {
        WorkItemEvent item = open();
        saveCeiling("autonomous");
        try (Connection c = dataSource.getConnection()) {
            WorkRunHoldOutbox.holdRunsOf(c, item.workItemId());
        }
        noReplacement(item, "policy_changed_requires_new_decision");
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", item.workItemId()));
    }

    @Test
    void benignObservationAndScansKeepTheOriginalResultDecision() throws Exception {
        WorkItemEvent item = open();
        String id = item.workItemId();
        append(item.withMilestone("POLICY_OBSERVED"));
        assertTrue(store.history(id).size() > item.gate().itemRevision());
        for (int scan = 0; scan < 2; scan++) {
            assertEquals(id, intake.reconcile(sources.get(source).orElseThrow(), item.issue(), null, "TEST-scan-" + scan));
            assertEquals(item.gate(), store.load(id).gate());
        }
        accept(item.gate()).statusCode(200);
        int size = store.history(id).size();
        accept(item.gate()).statusCode(200).body("reason", is("answer_already_applied"));
        assertEquals(size, store.history(id).size());
        WorkItemEvent next = store.load(id);
        assertEquals("deliver", next.phase());
        assertEquals(item.progress().execution().verification(), next.progress().execution().verification());
        assertEquals(item.progress().execution().runId(), next.progress().execution().runId());
        assertEquals("TEST-reviewed", next.progress().execution().acceptance().note());
        assertEquals(1, runCount(id));
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }
}
