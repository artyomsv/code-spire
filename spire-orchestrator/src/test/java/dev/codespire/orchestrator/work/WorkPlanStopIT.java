package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-plan-admin", roles = "spire-admin")
class WorkPlanStopIT extends WorkPlanRunFixture {
    @jakarta.inject.Inject WorkItemControl operator;

    @Test void takeoverWaitsForThePlanRunAndPreservesLateUsage() throws Exception {
        String id = planRunning("plan-approve", 123);
        assertFalse(externalClose(id));
        var command = dispatched();
        operator.suspend(id, "tracker", "TEST-takeover", "900123", null);
        assertState(store.load(id), "plan", "suspended", "human_takeover");
        assertFalse(externalClose(id));
        saga.on(artifact(command, plan(2)));
        var usage = store.load(id).progress();
        assertTrue(externalClose(id));
        assertEquals(usage, store.load(id).progress());
    }

    @Test void exhaustedDraftRetriesAreHistory() throws Exception {
        String id = planRunning("plan-approve", 123);
        String foreign = plan("e".repeat(64), List.of("TEST-step-1"));
        saga.on(artifact(dispatched(), foreign));
        saga.on(artifact(dispatched(), foreign));
        assertState(store.load(id), "plan", "awaiting_input", "plan_invalid");
        assertTrue(externalClose(id));
        assertState(store.load(id), "plan", "completed", "ticket_closed_externally");
    }

    private static final String NOTE = "TEST-delivered manually after label removal";

    private ValidatableResponse stop(String id, int revision) {
        return given().contentType("application/json")
                .body(Map.of("expectedRevision", revision, "note", NOTE, "operator", "TEST-forged", "subject", "TEST-forged"))
                .post("/api/work-items/" + id + "/stop-land").then();
    }

    @Test
    void anInvalidPlanCanEndAfterManualDeliveryWithoutRestoringTheLabel() throws Exception {
        String id = planRunning("plan-approve", 123);
        String foreign = plan("e".repeat(64), List.of("TEST-step-1"));
        saga.on(artifact(dispatched(), foreign));
        saga.on(artifact(dispatched(), foreign));
        WorkItemEvent before = store.load(id);
        assertState(before, "plan", "awaiting_input", "plan_invalid");
        assertNull(before.gate());
        stubArtifact(123, 50123, "TEST-delivered manually");
        forge.resetRequests();
        int revision = store.history(id).size();

        stop(id, revision).statusCode(200);
        assertTrue(forge.getAllServeEvents().isEmpty());
        WorkItemEvent stopped = store.load(id);
        assertState(stopped, "plan", "stopped", "work_item_stopped_by_operator");
        assertEquals(before.generation(), stopped.generation());
        assertEquals(revision + 1, store.history(id).size());
        assertEquals(1, milestones(id, "WORK_ITEM_STOPPED"));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT slot_reserved", id));
        given().get("/api/work-items/" + id).then().statusCode(200)
                .body("events.last().operator", is("TEST-plan-admin"))
                .body("events.last().note", is(NOTE));
    }

    @Test
    void stopSupersedesTheOpenPlanGateEvenWhenProvidersAreUnavailable() throws Exception {
        String id = planRunning("plan-approve", 122);
        saga.on(artifact(dispatched(), plan(2)));
        WorkGate gate = store.load(id).gate();
        assertEquals("OPEN", gate.state());
        forge.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(503)));
        forge.resetRequests();
        int revision = store.history(id).size();
        stop(id, revision).statusCode(200);
        assertTrue(forge.getAllServeEvents().isEmpty());
        assertEquals("SUPERSEDED", store.load(id).gate().state());
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED' AND version=?",
                gate.id(), gate.version() + 1));
        assertEquals(0, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id));
        assertEquals(409, transitions.answer(gate.id(), gate.version(), "TEST-old", true, null, "TEST-admin").status());
        assertEquals(revision + 1, store.history(id).size());
        assertEquals("stopped", store.load(id).workflowStatus());
    }

    @Test
    void pendingPlanIsRefusedOnlyOnSuccessfulStop() throws Exception {
        String id = planRunning("plan-approve", 124);
        int revision = store.history(id).size();
        stop(id, revision - 1).statusCode(409);
        String sql = "SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND kind='PLAN' AND state=?";
        assertEquals(1, count(sql, id, "pending"));
        stop(id, revision).statusCode(200);
        assertEquals(1, count(sql, id, "refused"));
    }
}
