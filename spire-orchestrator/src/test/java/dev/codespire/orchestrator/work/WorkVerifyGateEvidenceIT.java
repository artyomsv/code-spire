package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-verify-admin", roles = "spire-admin")
class WorkVerifyGateEvidenceIT extends WorkPreparedFixture {
    @Inject RunResultSaga saga;

    private WorkItemEvent open() throws Exception {
        String id = admit("autonomous", 91);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40),
                List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), "tool_missing"));
        WorkItemEvent item = store.load(id);
        assertEquals("verify_unverified", item.reason());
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
