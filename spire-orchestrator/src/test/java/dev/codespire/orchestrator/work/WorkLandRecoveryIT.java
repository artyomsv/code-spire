package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandRecoveryIT extends WorkLandFixture {
    private static final String POLICY = "policy_changed_requires_new_decision";

    // The old answer persisted only this event, without the new selection or a replacement.
    private WorkItemEvent stop(String id, String reason) {
        WorkItemEvent waiting = store.load(id);
        WorkGate gate = waiting.gate().resolve("SUPERSEDED", "TEST-old", "dashboard", "TEST-key", null);
        append(id, WorkItemLifecycle.state(waiting, "stopped", reason, "GATE_SUPERSEDED", gate, waiting.progress().reserve(false)));
        openAt(HEAD, "clean", "success");
        return store.load(id);
    }

    private WorkItemControl.LandRequest request(String id) {
        return new WorkItemControl.LandRequest(id, store.history(id).size(), "TEST-admin", "TEST-recover");
    }

    private record Expected(int status, String reason) {}

    private void post(String id, long revision, Expected expected) {
        given().contentType("application/json").body(new WorkItemResource.LandCommand(revision, "TEST-note"))
                .post("/api/work-items/" + id + "/recover-land").then().statusCode(expected.status()).body("reason", is(expected.reason()));
    }

    @ParameterizedTest
    @ValueSource(strings = {POLICY, "authority_changed_requires_new_decision", "labels_changed_requires_new_decision"})
    void recoversOnlyWithNewConsent(String reason) throws Exception {
        String id = atLandGate();
        if (POLICY.equals(reason)) {
            addUnusedMapping();
            observedAgain(id);
        } else if (reason.startsWith("authority")) allowAnotherActor();
        else ticketLabels(61);
        WorkItemEvent stopped = stop(id, reason);
        int revision = store.history(id).size();
        given().get("/api/work-items/" + id).then().statusCode(200).body("landRecoverable", is(true));
        post(id, revision - 1, new Expected(409, "work_item_changed"));
        assertEquals("retry_land_unavailable", control.retryLand(request(id)).reason());
        boolean restricted = reason.startsWith("labels");
        post(id, revision, new Expected(200, restricted ? "land_policy_changed" : "approval_required"));
        post(id, revision, new Expected(409, "work_item_changed"));
        WorkItemEvent next = assertRecovery(stopped, restricted);
        assertConsent(next, stopped);
    }

    private WorkItemEvent assertRecovery(WorkItemEvent stopped, boolean restricted) throws Exception {
        String id = stopped.workItemId();
        WorkItemEvent next = store.load(id);
        assertEquals(stopped.generation(), next.generation());
        assertEquals(stopped.admittedLimits(), next.admittedLimits());
        assertEquals(stopped.preparation(), next.preparation());
        assertEquals(stopped.progress().reserve(!restricted), next.progress());
        assertEquals(HEAD, next.control().observedHead());
        assertEquals(1, WorkItemTransitions.facts(store.history(id)).stream()
                .filter(e -> "GATE_SUPERSEDED".equals(e.milestone()) && stopped.gate().equals(e.gate())).count());
        given().get("/api/work-items/" + id).then().statusCode(200).body("landRecoverable", is(false))
                .body("events[-1].operator", is("TEST-land-admin")).body("events[-1].note", is("TEST-note"));
        land.drain();
        assertEquals(1, runCount(id));
        assertEquals(0, merges());
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        return next;
    }

    private void assertConsent(WorkItemEvent next, WorkItemEvent stopped) {
        String id = next.workItemId();
        if (WorkItemLifecycle.landHandedOver(next)) {
            assertEquals("land_policy_changed", next.reason());
            assertNull(next.gate());
        } else {
            assertEquals("waiting_approval", next.workflowStatus());
            assertNotEquals(stopped.gate().id(), next.gate().id());
            assertEquals(HEAD, next.gate().artifact());
            assertEquals(store.history(id).size(), next.gate().itemRevision());
            assertTrue(WorkContinuedLand.isExplicitAnswerRequired(store.history(id)));
            approve(id);
        }
    }

    @Test
    void lateDraftSpendSurvivesRecoveryAndCannotDecrease() throws Exception {
        String id = atLandGate();
        WorkItemEvent stopped = stop(id, POLICY);
        WorkProgress spent = stopped.progress().account(1, 1, 1);
        append(id, WorkItemLifecycle.state(stopped, "stopped", POLICY, "LATE_DRAFT_RESULT", stopped.gate(), spent));
        List<EventEnvelope> history = new ArrayList<>(store.history(id));
        history.add(EventEnvelope.domain(id, history.size(), "TEST", null, stopped.withMilestone("LATE_DRAFT_RESULT")));
        assertTrue(WorkLandRecoveryHistory.waiting(history).isEmpty());
        assertEquals(200, control.recoverLand(request(id)).status());
        assertEquals(spent.reserve(true), store.load(id).progress());
    }

    @Test
    void openGateAndRetargetedStopBothRefuseRecoveryWithoutWriting() throws Exception {
        String id = atLandGate();
        WorkItemControl.LandRequest open = request(id);
        assertEquals("land_recovery_unavailable", control.recoverLand(open).reason());
        assertEquals(open.expected(), store.history(id).size());
        WorkItemEvent stopped = stop(id, POLICY);
        String pull = pullJson("open", false, HEAD, "clean", null).replace("main", "TEST-other-base");
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pull)));
        WorkItemControl.LandRequest closed = request(id);
        assertEquals("land_head_moved", control.recoverLand(closed).reason());
        assertEquals(closed.expected(), store.history(id).size());
        assertEquals(stopped, store.load(id));
    }

    @Test
    void racingRequestsOnARetryOpeningProduceOneDecision() throws Exception {
        String id = approved();
        openAt(HEAD, "blocked", null);
        land.drain();
        handed(id, "land_blocked");
        assertEquals(200, control.retryLand(request(id)).status());
        assertEquals("LAND_RETRY_REQUESTED", store.load(id).milestone());
        stop(id, POLICY);
        addUnusedMapping();
        observedAgain(id);
        WorkItemControl.LandRequest request = request(id);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<WorkItemTransitions.Outcome> first = pool.submit(() -> control.recoverLand(request));
            Future<WorkItemTransitions.Outcome> second = pool.submit(() -> control.recoverLand(request));
            assertEquals(Set.of(200, 409), Set.of(first.get().status(), second.get().status()));
        }
        assertEquals(request.expected() + 1, store.history(id).size());
        assertEquals("GATE_OPENED", store.load(id).milestone());
        assertEquals(0, merges());
    }

    @Test
    void liveEvidenceCanVetoEvenAProvenStop() throws Exception {
        String id = atLandGate();
        WorkItemEvent stopped = stop(id, POLICY);
        WorkItemControl.LandRequest request = request(id);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(404)));
        assertEquals("land_read_failed", control.recoverLand(request).reason());
        openAt(MOVED, "clean", "success");
        assertEquals("land_head_moved", control.recoverLand(request).reason());
        mergedBy("900123");
        assertEquals("land_head_moved", control.recoverLand(request).reason());
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson("closed", false, HEAD, "unknown", null))));
        assertEquals("land_head_moved", control.recoverLand(request).reason());
        openAt(HEAD, "clean", "success");
        executeWith("INSERT INTO work_land_observation(work_item_id,generation,pr_number,delivery_id,reason) VALUES (?,?,901,?,?)",
                id, stopped.generation(), "TEST-pending", "merge_not_confirmed");
        assertEquals("readmission_merge_unconfirmed", control.recoverLand(request).reason());
        executeWith("UPDATE work_source SET enabled=false,revision=revision+1 WHERE id=?", source);
        assertEquals("source_unavailable", control.recoverLand(request).reason());
        assertEquals(stopped, store.load(id));
        assertEquals(0, merges());
    }

    @Test
    void authorityLostDuringTheForgeReadPreventsRecovery() throws Exception {
        String id = atLandGate();
        WorkItemEvent stopped = stop(id, POLICY);
        QuarkusMock.installMockForType(new WorkLandReads() {
            @Override String answerFailure(WorkItemEvent item, WorkSourceRegistry.Source observed, AnswerRequirements requirements) {
                assertTrue(requirements.replacement());
                assertDoesNotThrow(() -> execute("UPDATE work_source SET enabled=false,revision=revision+1 WHERE id=?", observed.id()));
                return null;
            }
        }, WorkLandReads.class);
        assertEquals("authority_changed_during_read", control.recoverLand(request(id)).reason());
        assertEquals(stopped, store.load(id));
    }

    @Test
    void recoveryOfAnUnknownItemCreatesNoHistory() {
        String id = "work-v1-" + "0".repeat(64);
        WorkItemControl.LandRequest request = new WorkItemControl.LandRequest(id, 1, "TEST-admin", "TEST-recover");
        assertThrows(jakarta.ws.rs.NotFoundException.class, () -> control.recoverLand(request));
        assertTrue(store.history(id).isEmpty());
    }

    @Test
    void unavailablePreparationLeavesTheHistoricalStopIntact() throws Exception {
        String id = atLandGate();
        stop(id, POLICY);
        List<EventEnvelope> history = store.history(id);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/71")).willReturn(aResponse().withStatus(503)));
        post(id, history.size() - 1, new Expected(409, "work_item_changed"));
        assertEquals(history, store.history(id));
        post(id, history.size(), new Expected(503, "artifacts_unavailable"));
        assertEquals(history, store.history(id));
    }

    @Test
    void changedPreparationBlocksRecovery() throws Exception {
        String id = atLandGate();
        WorkItemEvent stopped = stop(id, POLICY);
        stubArtifact(71, 57001, "TEST-edited");
        assertEquals(WorkGateEvidence.ARTIFACTS, control.recoverLand(request(id)).reason());
        assertEquals(stopped, store.load(id));
    }

    @Test
    void missingOrContradictoryHistoryCannotProveAStop() throws Exception {
        String id = atLandGate();
        WorkItemEvent waiting = store.load(id);
        WorkItemEvent stopped = stop(id, POLICY);
        List<EventEnvelope> history = new ArrayList<>(store.history(id));
        int last = history.size() - 1;
        assertFalse(WorkLandRecoveryHistory.waiting(history).isEmpty());
        List<EventEnvelope> retired = new ArrayList<>(history);
        retired.set(0, EventEnvelope.domain(id, 0, "TEST", null, waiting.withMilestone("WORK_ITEM_RETIRED")));
        assertTrue(WorkLandRecoveryHistory.waiting(retired).isEmpty());
        for (String state : Set.of("EXPIRED", "REJECTED", "APPROVED")) {
            WorkGate gate = waiting.gate().resolve(state, "TEST-old", "TEST-key", null);
            WorkItemEvent other = WorkItemLifecycle.state(stopped, "stopped", POLICY, "GATE_SUPERSEDED", gate, stopped.progress());
            history.set(last, EventEnvelope.domain(id, last, "TEST", null, other));
            assertTrue(WorkLandRecoveryHistory.waiting(history).isEmpty());
        }
        for (WorkItemEvent other : java.util.List.of(stopped.readmit(), stopped.withMilestone("LAND_STOPPED"),
                WorkItemLifecycle.state(stopped, "stopped", "gate_expired", "GATE_SUPERSEDED", stopped.gate(), stopped.progress()),
                WorkItemLifecycle.state(stopped, "stopped", POLICY, "GATE_SUPERSEDED", stopped.gate(),
                        stopped.progress().withExecution(stopped.progress().execution().reviewed("TEST-wrong"))))) {
            history.set(last, EventEnvelope.domain(id, last, "TEST", null, other));
            assertTrue(WorkLandRecoveryHistory.waiting(history).isEmpty());
        }
    }

    @Test
    void interveningEventsAndMissingOpeningsBlockRecovery() throws Exception {
        String id = atLandGate();
        WorkItemEvent waiting = store.load(id);
        WorkItemEvent stopped = stop(id, POLICY);
        List<EventEnvelope> history = new ArrayList<>(store.history(id));
        int last = history.size() - 1;
        history.set(last, EventEnvelope.domain(id, last, "TEST", null, waiting.withMilestone("HUMAN_TAKEOVER")));
        history.add(EventEnvelope.domain(id, last + 1, "TEST", null, stopped));
        assertTrue(WorkLandRecoveryHistory.waiting(history).isEmpty());
        history = new ArrayList<>(store.history(id));
        history.remove((int) stopped.gate().itemRevision() - 1);
        assertTrue(WorkLandRecoveryHistory.waiting(history).isEmpty());
        append(id, stopped.withMilestone("LAND_STOPPED"));
        post(id, store.history(id).size(), new Expected(409, "land_recovery_unavailable"));
        given().get("/api/work-items/" + id).then().statusCode(200).body("landRecoverable", is(false));
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void viewerCannotRequestRecovery() {
        given().contentType("application/json").body(new WorkItemResource.LandCommand(1, "TEST-note"))
                .post("/api/work-items/TEST-item/recover-land").then().statusCode(403);
    }
}
