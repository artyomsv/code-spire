package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

/** A verify result decision survives bookkeeping and refuses a changed build; a stale answer opens one replacement. */
@QuarkusTest
@TestSecurity(user = "TEST-verify-admin", roles = "spire-admin")
class WorkVerifyGateEvidenceIT extends WorkVerifyGateFixture {
    private void rejectOnce(WorkItemEvent item) throws Exception {
        String id = item.workItemId();
        WorkGate gate = item.gate();
        int revision = store.history(id).size();
        long gates = count("SELECT count(*) FROM work_item_gate WHERE work_item_id=?", id);
        // Simulate a queued redelivery of the build while the verify decision is open.
        execute("UPDATE work_run_effect SET state='pending' WHERE work_item_id=?", id);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='pending'", id));
        for (String reason : List.of("verify_stopped_by_operator", "answer_already_applied")) {
            var answer = rejectGate(gate);
            assertEquals(200, answer.status());
            assertEquals(reason, answer.reason());
            assertEquals(revision + 1, store.history(id).size());
            WorkItemEvent stopped = store.load(id);
            assertEquals("stopped", stopped.workflowStatus());
            assertEquals("GATE_RESOLVED", stopped.milestone());
            assertEquals(gate.resolve("REJECTED", "TEST-admin", "dashboard", "TEST-stop", "TEST-finished"), stopped.gate());
            assertEquals(gates, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=?", id));
            assertEquals(0, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id));
            assertEquals(0, count("SELECT count(*) FROM work_item WHERE id=? AND slot_reserved", id));
            assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='refused'", id));
            assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", item.progress().execution().runId()));
            assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
        }
        dispatcher.drain();
        assertEquals(1, heldCommands.size());
    }

    @Test
    void rejectWithoutReplacementEvenWhenVerifyIsNowOff() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("suggest");
        rejectOnce(item);
    }

    @Test
    void rejectFailedChecksAfterAuthorityChange() throws Exception {
        WorkItemEvent item = openFailed();
        allowAnotherActor();
        rejectOnce(item);
    }

    @Test
    void rejectAfterLabelReapplication() throws Exception {
        WorkItemEvent item = openUnverified();
        var event = mapper.createObjectNode().put("id", 555).put("event", "labeled").put("created_at", "2026-09-15T00:00:00Z");
        event.putObject("label").put("name", "TEST-autonomous");
        event.putObject("actor").put("id", 900123);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/91/timeline?per_page=100&page=1"))
                .willReturn(okJson(mapper.createArrayNode().add(event).toString())));
        assertNotEquals(item.policy().applied(), transitions.select(transitions.observe(item), item).applied());
        rejectOnce(item);
    }

    @Test
    void authorityChangeCannotHideAnotherVerificationAttemptFromReject() throws Exception {
        WorkItemEvent item = openUnverified();
        allowAnotherActor();
        WorkExecution execution = item.progress().execution();
        WorkVerification result = execution.verification();
        var changed = execution.verified(new WorkVerification(UUID.randomUUID(), result.head(),
                result.outcome(), result.reason(), result.checks()));
        append(WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "POLICY_OBSERVED",
                item.gate(), item.progress().withExecution(changed)));
        assertEquals("item_changed_requires_new_decision", rejectGate(item.gate()).reason());
        assertEquals("SUPERSEDED", store.load(item.workItemId()).gate().state());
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
        WorkItemEvent item = openUnverified();
        WorkExecution execution = item.progress().execution();
        WorkVerification result = execution.verification();
        changedExecution(item, execution.verified(new WorkVerification(UUID.randomUUID(), result.head(),
                result.outcome(), result.reason(), result.checks())));
    }

    @Test
    void changedResultOfTheSameAttemptRequiresANewDecision() throws Exception {
        WorkItemEvent item = openUnverified();
        WorkExecution execution = item.progress().execution();
        changedExecution(item, execution.verified(new WorkVerification(execution.verificationAttempt(), execution.head(),
                WorkVerification.Outcome.UNVERIFIED, "timed_out", List.of())));
    }

    @Test
    void aDifferentBuildCannotInheritTheDecision() throws Exception {
        WorkItemEvent item = openUnverified();
        WorkExecution execution = item.progress().execution();
        changedExecution(item, new WorkExecution("TEST-other-run", execution.build(), execution.head(),
                execution.verificationAttempt(), execution.verification(), null, null));
    }

    @Test
    void changedHeadCannotInheritTheDecision() throws Exception {
        WorkItemEvent item = openUnverified();
        WorkExecution execution = item.progress().execution();
        WorkVerification result = new WorkVerification(execution.verificationAttempt(), "c".repeat(40),
                WorkVerification.Outcome.UNVERIFIED, "tool_missing", List.of());
        changedExecution(item, new WorkExecution(execution.runId(), execution.build(), result.head(),
                result.attemptId(), result, null, null));
    }

    @Test
    void changedStepCannotInheritTheDecision() throws Exception {
        refused(openUnverified().stepped(WorkSteps.of(2)));
    }

    @Test
    void aPermissionGateCannotReplaceTheResultQuestion() throws Exception {
        WorkItemEvent item = openUnverified();
        refused(WorkItemLifecycle.state(item, item.workflowStatus(), "approval_required", "TEST-purpose",
                item.gate(), item.progress()));
    }

    @Test
    void concurrentStaleAnswersAfterAnAuthorityScanCreateOneReplacement() throws Exception {
        WorkItemEvent item = openUnverified();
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
        WorkItemEvent item = openFailed();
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

    @Test
    void benignObservationAndScansKeepTheOriginalResultDecision() throws Exception {
        WorkItemEvent item = openUnverified();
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
