package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

/** When a stale verify answer may not open a replacement, and when a replacement's retry must wait. */
@QuarkusTest
@TestSecurity(user = "TEST-verify-admin", roles = "spire-admin")
class WorkVerifyGateReplacementIT extends WorkVerifyGateFixture {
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
    void rejectCannotBypassExpiryAfterPolicyChange() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { return item.gate().expiresAt(); }
        }, WorkClock.class);
        assertEquals("gate_expired", rejectGate(item.gate()).reason());
        assertEquals("EXPIRED", store.load(item.workItemId()).gate().state());
    }

    @Test
    void unavailableArtifactStillBlocksRejectAfterPolicySave() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/71")).willReturn(aResponse().withStatus(503)));
        assertEquals(503, rejectGate(item.gate()).status());
        assertEquals(item.gate(), store.load(item.workItemId()).gate());
    }

    @Test
    void rejectCannotBypassChangedArtifactAfterPolicySave() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        stubArtifact(71, 57001, "TEST-edited");
        assertEquals("artifacts_changed_requires_new_decision", rejectGate(item.gate()).reason());
        assertEquals("SUPERSEDED", store.load(item.workItemId()).gate().state());
    }

    @Test
    void rejectCannotBypassChangedGenerationAfterPolicySave() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        append(item.readmit().decision(item.policyRevision(), item.authority(), item.policy(), item.phase(),
                item.workflowStatus(), item.reason(), "TEST-generation", item.gate(), item.progress()));
        assertEquals("generation_changed_requires_new_decision", rejectGate(item.gate()).reason());
        assertEquals("SUPERSEDED", store.load(item.workItemId()).gate().state());
    }

    @Test
    void expiryTakesPriorityOverAReauthorizablePolicyChange() throws Exception {
        WorkItemEvent item = openUnverified();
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
        WorkItemEvent item = openUnverified();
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
        WorkItemEvent item = openUnverified();
        saveCeiling("suggest");
        noReplacement(item, "policy_changed_requires_new_decision");
        assertEquals("stopped", store.load(item.workItemId()).workflowStatus());
    }

    @Test
    void revokedLabelApplierForbidsReplacement() throws Exception {
        WorkItemEvent item = openUnverified();
        administration.removeActor(source, "900123", item.authority().sourceRevision());
        noReplacement(item, "authority_changed_requires_new_decision");
    }

    @Test
    void changedArtifactTakesPriorityOverPolicyAndForbidsReplacement() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        stubArtifact(71, 57001, "TEST-edited");
        noReplacement(item, "artifacts_changed_requires_new_decision");
        assertEquals("awaiting_input", store.load(item.workItemId()).workflowStatus());
    }

    @Test
    void changedGenerationCannotReuseAHeldRun() throws Exception {
        WorkItemEvent item = openUnverified();
        append(item.readmit().decision(item.policyRevision(), item.authority(), item.policy(), item.phase(),
                item.workflowStatus(), item.reason(), "TEST-generation", item.gate(), item.progress()));
        noReplacement(item, "generation_changed_requires_new_decision");
    }

    @Test
    void policyConflictCannotHideStepDrift() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        append(item.stepped(WorkSteps.of(2)).withMilestone("POLICY_OBSERVED"));
        noReplacement(item, "item_changed_requires_new_decision");
    }

    @Test
    void changedFactoryCheckpointForbidsReplacement() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        executeWith("UPDATE factory_run SET checkpoint_head=? WHERE run_id=?", "c".repeat(40), item.progress().execution().runId());
        noReplacement(item, "policy_changed_requires_new_decision");
    }

    @Test
    void differentRecordedOutcomePreventsReopening() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        executeWith("UPDATE work_verify_effect SET outcome='FAILED' WHERE attempt_id=?", item.progress().attemptId());
        noReplacement(item, "policy_changed_requires_new_decision");
    }

    @Test
    void alreadyCancelledBuildIsNeverRevived() throws Exception {
        WorkItemEvent item = openUnverified();
        saveCeiling("autonomous");
        try (Connection c = dataSource.getConnection()) {
            WorkRunHoldOutbox.holdRunsOf(c, item.workItemId());
        }
        noReplacement(item, "policy_changed_requires_new_decision");
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", item.workItemId()));
    }

    @Test
    void retryFromAReplacementWaitsUntilTheResultIsApplied() throws Exception {
        WorkItemEvent item = openFailed();
        String id = item.workItemId();
        Object attempt = item.progress().attemptId();
        executeWith("UPDATE work_verify_effect SET state='reported' WHERE attempt_id=?", attempt);
        saveCeiling("autonomous");
        WorkGate old = item.gate();
        var refused = transitions.answer(old.id(), old.version(), "TEST-stale", true, null, "TEST-admin");
        assertEquals("policy_changed_requires_new_decision", refused.reason());
        WorkGate fresh = refused.item().gate();
        assertNotEquals(old.id(), fresh.id());
        var pending = transitions.answer(fresh.id(), fresh.version(), "TEST-retry", true, null, "TEST-admin");
        assertEquals(503, pending.status());
        assertEquals("verify_result_pending", pending.reason());
        assertEquals(fresh, store.load(id).gate());
        executeWith("UPDATE work_verify_effect SET state='applied' WHERE attempt_id=?", attempt);
        assertEquals(200, transitions.answer(fresh.id(), fresh.version(), "TEST-retry", true, null, "TEST-admin").status());
        dispatcher.drain();
        assertEquals(item.progress().execution().runId(), heldCommands.getLast().execution().startFromRunId());
    }
}
