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
class WorkRejectionEvidenceIT extends WorkGateEvidenceFixture {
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

}
