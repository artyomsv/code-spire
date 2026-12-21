package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-gate-admin", roles = "spire-admin")
class WorkGateEvidenceIT extends WorkPolicyFixture {
    private WorkItemEvent open() throws Exception {
        configureClamp();
        WorkItemEvent running = startSpecification();
        assertEquals(200, transitions.complete(itemId, completed(running)).status());
        WorkItemEvent item = store.load(itemId);
        assertEquals("plan", item.phase());
        assertEquals("OPEN", item.gate().state());
        return item;
    }

    private void scan(WorkGate gate) {
        assertEquals(itemId, intake.reconcile(sources.get(source).orElseThrow(), issue, null, "TEST-scan-" + UUID.randomUUID()));
        assertEquals(gate, store.load(itemId).gate());
    }

    private void approve(WorkGate gate) {
        given().contentType("application/json").body(new WorkGateResource.Answer(gate.version(), "TEST-answer", true, "TEST-note"))
                .post("/api/approvals/" + gate.id() + "/answer").then().statusCode(200);
        assertEquals("APPROVED", transitions.gateFromHistory(itemId, gate.id()).state());
        assertEquals("active", store.load(itemId).workflowStatus());
    }

    private void refused(WorkGate gate, String reason) throws Exception {
        given().contentType("application/json").body(new WorkGateResource.Answer(gate.version(), "TEST-answer", true, "TEST-note"))
                .post("/api/approvals/" + gate.id() + "/answer").then().statusCode(409).body("reason", is(reason));
        WorkItemEvent item = store.load(itemId);
        assertEquals(reason, item.reason());
        assertEquals("SUPERSEDED", item.gate().state());
        assertFalse(item.progress().reserved());
        assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", itemId));
    }

    private void append(WorkItemEvent item) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                store.appendDecision(c, store.history(itemId), item, "TEST-event");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private void rejectOnce(WorkGate gate) throws Exception {
        int revision = store.history(itemId).size();
        for (String reason : List.of("gate_rejected", "answer_already_applied")) {
            given().contentType("application/json")
                    .body(new WorkGateResource.Answer(gate.version(), "TEST-reject", false, "TEST-delivered"))
                    .post("/api/approvals/" + gate.id() + "/answer").then().statusCode(200).body("reason", is(reason));
            WorkItemEvent item = store.load(itemId);
            assertEquals(revision + 1, store.history(itemId).size());
            assertEquals("stopped", item.workflowStatus());
            assertEquals("GATE_RESOLVED", item.milestone());
            assertEquals(gate.resolve("REJECTED", "TEST-gate-admin", "dashboard", "TEST-reject", "TEST-delivered"), item.gate());
            assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=?", itemId));
            assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='REJECTED' AND version=?",
                    gate.id(), gate.version() + 1));
            assertEquals(0, count("SELECT count(*) FROM work_item WHERE id=? AND slot_reserved", itemId));
            assertEquals(0, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='plan'", itemId));
        }
    }

    @Test
    void planOpenedBeforeProfileSaveCanStillBeRejected() throws Exception {
        WorkGate gate = open().gate();
        lower(ceiling);
        assertEquals(gate.policyRevision() + 1, policies.get(repository).revision());
        rejectOnce(gate);
        int revision = store.history(itemId).size();
        assertEquals(409, transitions.answer(gate.id(), gate.version(), "TEST-reject", false,
                "TEST-different-note", "TEST-gate-admin").status());
        assertEquals(revision, store.history(itemId).size());
    }

    @Test
    void removedLabelDoesNotRequireReadmissionToReject() throws Exception {
        WorkGate gate = open().gate();
        ObjectNode changed = ticket();
        changed.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(changed.toString())));
        scan(gate);
        assertNull(store.load(itemId).policy().selected());
        rejectOnce(gate);
    }

    @Test
    void authorityChangeDoesNotPreventDashboardRejection() throws Exception {
        WorkGate gate = open().gate();
        allowAnotherActor();
        rejectOnce(gate);
    }

    @Test
    void policySaveCannotHideAChangedPhaseFromReject() throws Exception {
        WorkItemEvent item = open();
        lower(ceiling);
        append(item.decision(item.policyRevision(), item.authority(), item.policy(), "build",
                item.workflowStatus(), item.reason(), "TEST-phase", item.gate(), item.progress()));
        WorkGate gate = item.gate();
        var result = transitions.answer(gate.id(), gate.version(), "TEST-reject", false, null, "TEST-admin");
        assertEquals(409, result.status());
        assertEquals("phase_changed_requires_new_decision", result.reason());
        assertEquals("SUPERSEDED", store.load(itemId).gate().state());
    }

    @Test
    void policySaveCannotHideObservationOfAnotherIssue() throws Exception {
        WorkItemEvent item = open();
        lower(ceiling);
        var observed = transitions.observe(item);
        var ref = issue.ref();
        var other = new WorkIssueLocation(new WorkIssueRef(ref.type(), ref.origin(), ref.projectId(), "50002"),
                issue.issueKey(), issue.link());
        var wrong = new WorkItemTransitions.Observation(observed.source(), observed.policy(),
                new WorkEvidence(other, observed.evidence().labels(), null), observed.artifacts(), observed.preparation());
        var evidence = new WorkGateEvidence(store.history(itemId), wrong, transitions.select(wrong, item));
        assertEquals("item_changed_requires_new_decision", evidence.conflict(WorkGateEvidence.Decision.REJECT));
        assertEquals("item_changed_requires_new_decision", evidence.conflict(WorkGateEvidence.Decision.CONTINUE));
    }

    @Test
    void unchangedScanKeepsTheOriginalPlanApproval() throws Exception {
        WorkGate gate = open().gate();
        scan(gate);
        approve(gate);
    }

    @Test
    void repeatedScansAndDuplicateAnswersStartPlanOnce() throws Exception {
        WorkGate gate = open().gate();
        scan(gate);
        scan(gate);
        approve(gate);
        long size = store.history(itemId).size();
        approve(gate);
        assertEquals(size, store.history(itemId).size());
        assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='plan'", itemId));
    }

    @Test
    void renamedSourceAndAccountKeepThePlanGateBeforeScan() throws Exception {
        approve(renameSourceAndAccount().gate());
    }

    @Test
    void renamedSourceAndAccountKeepThePlanGateAfterScan() throws Exception {
        WorkGate gate = renameSourceAndAccount().gate();
        scan(gate);
        approve(gate);
    }

    private WorkItemEvent renameSourceAndAccount() throws Exception {
        WorkItemEvent item = open();
        var before = transitions.observe(item);
        var version = before.source().version();
        administration.edit(source, new WorkSourceAdministration.Edit("TEST-source-" + UUID.randomUUID(), account, true, version.source()));
        providers.update(account, new ProviderInput("TEST-account-" + UUID.randomUUID(), "github", forge.baseUrl(),
                "bearer", null, null, "TEST-bot", true, List.of(), "TEST-bot", null, "FACTORY")).orElseThrow();
        var after = sources.get(source).orElseThrow().version();
        assertTrue(after.source() > version.source());
        assertTrue(after.account() > version.account());
        try (Connection c = dataSource.getConnection()) {
            assertFalse(transitions.current(c, before), "Even harmless saves require a new remote read");
        }
        assertEquals(item.gate(), store.load(itemId).gate());
        return item;
    }

    private static ResolveGate review(WorkGate gate) {
        return new ResolveGate(gate.id(), gate.version(), "TEST-review", true, null, "TEST-reviewer",
                ResolveGate.Channel.PR_REVIEW, gate.generation(), gate.artifact());
    }

    @Test
    void aChannelAnswerMeasuredBeforeASaveIsRetried() throws Exception {
        WorkGate gate = open().gate();
        var measured = new WorkItemTransitions.Measured(sources.get(source).orElseThrow(), 0);
        administration.edit(source, new WorkSourceAdministration.Edit("TEST-source-" + UUID.randomUUID(), account, true,
                gate.authority().sourceRevision()));
        var result = transitions.answer(review(gate), measured);
        assertEquals(503, result.status());
        assertEquals("authority_changed_during_read", result.reason());
        assertEquals(gate, store.load(itemId).gate());
    }

    @Test
    void aDenySavedAfterTheReviewersCheckIsRetried() throws Exception {
        WorkGate gate = open().gate();
        var live = sources.get(source).orElseThrow();
        var measured = new WorkItemTransitions.Measured(live, 0);
        executeWith("INSERT INTO repository_fix_actor(repository_id,actor_id,effect) VALUES (?,?,'DENY')",
                live.repositoryId(), "TEST-reviewer");
        // The fixture's repository delete removes the row.
        var result = transitions.answer(review(gate), measured);
        assertEquals(503, result.status());
        assertEquals("authority_changed_during_read", result.reason());
        assertEquals(gate, store.load(itemId).gate());
    }

    @Test
    void expandedTrackerPermissionsRequireFreshAuthorizationEvenWithTheSameAppliedLabels() throws Exception {
        WorkItemEvent item = open();
        allowAnotherActor();
        scan(item.gate());
        assertEquals(item.policy(), store.load(itemId).policy());
        refused(item.gate(), "authority_changed_requires_new_decision");
    }

    @Test
    void revokedTrackerCannotAnswerAndDashboardCannotReuseOldPermissions() throws Exception {
        WorkGate gate = open().gate();
        administration.removeActor(source, "900123", gate.authority().sourceRevision());
        var answer = new ResolveGate(gate.id(), gate.version(), "TEST-tracker", true, null, "900123",
                ResolveGate.Channel.TRACKER, gate.generation(), gate.artifact());
        assertEquals(403, transitions.answer(answer).status());
        var reject = new ResolveGate(gate.id(), gate.version(), "TEST-reject", false, null, "900123",
                ResolveGate.Channel.TRACKER, gate.generation(), gate.artifact());
        assertEquals(403, transitions.answer(reject).status());
        assertEquals(gate, store.load(itemId).gate());
        refused(gate, "authority_changed_requires_new_decision");
    }

    @Test
    void unavailableTrackerLeavesTheOriginalGateOpenAfterASave() throws Exception {
        WorkGate gate = open().gate();
        administration.edit(source, new WorkSourceAdministration.Edit("TEST-source-" + UUID.randomUUID(), account, true,
                gate.authority().sourceRevision()));
        forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(404)));
        given().contentType("application/json").body(new WorkGateResource.Answer(gate.version(), "TEST-answer", true, null))
                .post("/api/approvals/" + gate.id() + "/answer").then().statusCode(503);
        assertEquals(gate, store.load(itemId).gate());
    }

    @Test
    void lateAccountingKeepsTheDecisionAndItsDeadline() throws Exception {
        WorkItemEvent item = open();
        append(WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "LATE_BUILD_RESULT",
                item.gate(), item.progress().account(1, 2, 3)));
        assertEquals(item.gate(), store.load(itemId).gate());
        approve(item.gate());
        assertEquals(item.progress().calls() + 3, store.load(itemId).progress().calls());
    }

    @Test
    void identicalPolicySavedAtANewRevisionRequiresANewDecision() throws Exception {
        WorkItemEvent item = open();
        lower(ceiling);
        assertEquals(item.policyRevision() + 1, policies.get(repository).revision());
        assertEquals(item.policy(), transitions.select(transitions.observe(item), item));
        refused(item.gate(), "policy_changed_requires_new_decision");
    }

    @Test
    void changedAccountWithIdenticalRevisionsSurvivesAsTheCauseAfterScan() throws Exception {
        WorkItemEvent item = open();
        UUID replacement = UUID.fromString(providers.create(new ProviderInput("TEST-account-" + UUID.randomUUID(),
                "github", forge.baseUrl(), "bearer", null, "TEST-token", "TEST-bot", true, List.of(), "TEST-bot", null, "FACTORY")).id());
        try {
            WorkItemTransitions.Observation before = transitions.observe(item);
            executeWith("UPDATE work_source SET account_id=? WHERE id=?", replacement, source);
            assertEquals(before.source().version(), sources.get(source).orElseThrow().version());
            try (Connection c = dataSource.getConnection()) {
                assertFalse(transitions.current(c, before), "The locked recheck must detect a rebind during the read");
            }
            scan(item.gate());
            assertEquals(replacement, store.load(itemId).authority().accountId());
            refused(item.gate(), "authority_changed_requires_new_decision");
        } finally {
            executeWith("UPDATE work_source SET account_id=? WHERE id=?", account, source);
            execute("DELETE FROM scm_provider WHERE id=?", replacement);
        }
    }

    @Test
    void generationChangeRequiresANewDecision() throws Exception {
        WorkItemEvent item = open();
        append(item.readmit().decision(item.policyRevision(), item.authority(), item.policy(), item.phase(),
                item.workflowStatus(), item.reason(), "TEST-generation", item.gate(), item.progress()));
        refused(item.gate(), "generation_changed_requires_new_decision");
    }

    @Test
    void phaseChangeRequiresANewDecision() throws Exception {
        WorkItemEvent item = open();
        append(item.decision(item.policyRevision(), item.authority(), item.policy(), "build",
                item.workflowStatus(), item.reason(), "TEST-phase", item.gate(), item.progress()));
        refused(item.gate(), "phase_changed_requires_new_decision");
    }

    @Test
    void removedLabelStillConflictsAfterScan() throws Exception {
        WorkItemEvent item = open();
        ObjectNode changed = ticket();
        changed.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(changed.toString())));
        scan(item.gate());
        assertTrue(store.load(itemId).policy().applied().isEmpty());
        refused(item.gate(), "labels_changed_requires_new_decision");
    }

    @Test
    void anotherAllowedApplierStillConflictsAfterScan() throws Exception {
        allowAnotherActor();
        WorkItemEvent item = open();
        audit("900456");
        scan(item.gate());
        WorkPolicy.Selection updated = store.load(itemId).policy();
        assertEquals(item.policy().selected(), updated.selected());
        assertNotEquals(item.policy().applied(), updated.applied());
        refused(item.gate(), "labels_changed_requires_new_decision");
    }

    @Test
    void liveLabelChangeConflictsBeforeAnyScan() throws Exception {
        WorkGate gate = open().gate();
        audit("900456");
        refused(gate, "labels_changed_requires_new_decision");
    }

    @Test
    void missingOpeningCannotAuthorizeWork() throws Exception {
        WorkItemEvent item = open();
        appendWithRevision(item, Long.MAX_VALUE);
        refused(item.gate(), "item_changed_requires_new_decision");
    }

    @Test
    void differentGateAtTheOpeningRevisionCannotAuthorizeWork() throws Exception {
        WorkItemEvent item = open();
        WorkGate gate = item.gate();
        append(WorkItemLifecycle.state(item, "stopped", "TEST-replaced", "GATE_SUPERSEDED",
                gate.resolve("SUPERSEDED", null, null, null), item.progress().reserve(false)));
        WorkGate different = new WorkGate(UUID.randomUUID(), gate.version(), gate.state(), gate.phase(), gate.generation(),
                gate.itemRevision(), gate.policyRevision(), gate.authority(), gate.artifact(), gate.openedAt(), gate.expiresAt(),
                null, null, null, null);
        append(WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "POLICY_OBSERVED", different, item.progress()));
        refused(different, "item_changed_requires_new_decision");
    }

    private void appendWithRevision(WorkItemEvent item, long revision) {
        WorkGate gate = item.gate();
        WorkGate changed = new WorkGate(gate.id(), gate.version(), gate.state(), gate.phase(), gate.generation(),
                revision, gate.policyRevision(), gate.authority(), gate.artifact(), gate.openedAt(), gate.expiresAt(),
                null, null, null, null);
        append(WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "POLICY_OBSERVED", changed, item.progress()));
    }

    @Test
    void wrongVersionAndBindingLeaveOriginalGateOpen() throws Exception {
        WorkGate gate = open().gate();
        given().contentType("application/json").body(new WorkGateResource.Answer(gate.version() + 1, "TEST-version", true, null))
                .post("/api/approvals/" + gate.id() + "/answer").then().statusCode(409).body("reason", is("gate_changed"));
        ResolveGate wrong = new ResolveGate(gate.id(), gate.version(), "TEST-binding", true, null,
                "TEST-gate-admin", ResolveGate.Channel.DASHBOARD, gate.generation(), "TEST-other");
        assertEquals("gate_binding_mismatch", transitions.answer(wrong).reason());
        assertEquals(gate, store.load(itemId).gate());
        approve(gate);
    }
}
