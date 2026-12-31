package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandGateReplacementIT extends WorkLandThreadsFixture {
    private static final String POLICY = "policy_changed_requires_new_decision";

    @Test
    void onlySeparateConsentResolvesThreadsAndMergesOnce() throws Exception {
        String id = atLandGate();
        WorkItemEvent before = store.load(id);
        WorkGate old = before.gate();
        long holds = count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id);
        addUnusedMapping();
        openAt(HEAD, "clean", "success");
        clockAt(old.openedAt().plusSeconds(10));
        given().contentType("application/json").body(new WorkGateResource.Answer(old.version(), "TEST-old", true, "TEST-note"))
                .post("/api/approvals/" + old.id() + "/answer").then().statusCode(409).body("reason", is(POLICY));
        WorkItemEvent fresh = replacement(before, POLICY);
        WorkGate closed = transitions.gateFromHistory(id, old.id());
        assertEquals("TEST-old", closed.answerKey());
        assertEquals("TEST-note", closed.note());
        assertEquals("dashboard", closed.channel());
        assertEquals(old.policyRevision() + 1, fresh.gate().policyRevision());
        assertTrue(fresh.gate().expiresAt().isAfter(old.expiresAt()));
        assertEquals("gate_changed", answer(old).reason());
        land.drain();
        assertEquals(holds, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        assertEquals(0, replies());
        assertEquals(0, resolves());
        assertEquals(0, merges());
        approve(id);
        land.drain();
        land.drain();
        landed(id);
        assertEquals(1, resolves());
        assertEquals(1, merges());
    }

    private WorkItemEvent replacement(WorkItemEvent before, String reason) throws Exception {
        String id = before.workItemId();
        WorkItemEvent fresh = store.load(id);
        List<EventEnvelope> history = store.history(id);
        WorkItemEvent closed = (WorkItemEvent) history.get(history.size() - 2).payload();
        assertEquals("GATE_SUPERSEDED", closed.milestone());
        assertEquals(reason, closed.reason());
        assertEquals("SUPERSEDED", closed.gate().state());
        assertEquals(before.gate().id(), closed.gate().id());
        assertTrue(closed.progress().reserved());
        assertEquals("GATE_OPENED", fresh.milestone());
        assertEquals("waiting_approval", fresh.workflowStatus());
        assertEquals("land", fresh.phase());
        assertNotEquals(before.gate().id(), fresh.gate().id());
        assertEquals(HEAD, fresh.gate().artifact());
        assertEquals(history.size(), fresh.gate().itemRevision());
        assertEquals(fresh.gate().openedAt().plusSeconds(fresh.policy().limits().gateTtlSeconds()), fresh.gate().expiresAt());
        assertEquals(before.generation(), fresh.generation());
        assertEquals(before.preparation(), fresh.preparation());
        assertEquals(before.admittedLimits(), fresh.admittedLimits());
        assertEquals(before.progress(), fresh.progress());
        assertEquals(before.steps(), fresh.steps());
        assertEquals(1, runCount(id));
        given().queryParam("item", id).get("/api/approvals").then().statusCode(200).body("size()", is(1))
                .body("[0].gate.id", is(fresh.gate().id().toString())).body("[0].prReviewAvailable", is(false));
        return fresh;
    }

    @Test
    void refreshCanReplaceButNeverApproveEvenWhenTheDecisionIsCurrent() throws Exception {
        String id = atLandGate();
        WorkItemEvent before = store.load(id);
        openAt(HEAD, "clean", "success");
        int revision = store.history(id).size();
        ticketLabels(61);
        given().queryParam("item", id).get("/api/approvals").then().statusCode(200)
                .body("[0].freshness.changes", org.hamcrest.Matchers.hasItem("labels_changed_requires_new_decision"));
        ticketLabels(61, "TEST-autonomous-land");
        refresh(before.gate(), "TEST-current", "land_refresh_unavailable");
        assertEquals(revision, store.history(id).size());
        assertEquals(before.gate(), store.load(id).gate());
        addUnusedMapping();
        refresh(before.gate(), "TEST-stale", POLICY);
        WorkItemEvent fresh = replacement(before, POLICY);
        List<EventEnvelope> history = store.history(id);
        given().queryParam("item", id).get("/api/approvals").then().statusCode(200)
                .body("[0].prReviewDetail", org.hamcrest.Matchers.containsString("Approve this new land decision"));
        assertEquals(history, store.history(id));
        given().contentType("application/json").body(new WorkGateResource.Answer(fresh.gate().version() + 1, "TEST-version", true, null))
                .post("/api/approvals/" + fresh.gate().id() + "/answer").then().statusCode(409).body("reason", is("gate_changed"));
        assertEquals(history, store.history(id));
        refresh(before.gate(), "TEST-stale", "gate_changed");
        refresh(fresh.gate(), "TEST-fresh", "land_refresh_unavailable");
        assertEquals(history, store.history(id));
        assertEquals(fresh.gate(), store.load(id).gate());
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, merges());
    }

    private void refresh(WorkGate gate, String key, String reason) {
        given().contentType("application/json").body(new WorkGateResource.Revision(gate.version(), key, null))
                .post("/api/approvals/" + gate.id() + "/refresh-land").then().statusCode(409).body("reason", is(reason));
    }

    @Test
    void invalidRefreshAndUnverifiedAcceptanceCannotResolveLand() throws Exception {
        String id = atLandGate();
        WorkGate gate = store.load(id).gate();
        int revision = store.history(id).size();
        given().contentType("application/json").body(new WorkGateResource.Revision(gate.version(), " ", null))
                .post("/api/approvals/" + gate.id() + "/refresh-land").then().statusCode(400);
        ResolveGate command = new ResolveGate(gate.id(), gate.version(), "TEST-accept", true, "TEST-note",
                "TEST-admin", ResolveGate.Channel.DASHBOARD, gate.generation(), gate.artifact(), true);
        assertEquals("gate_binding_mismatch", transitions.answer(command).reason());
        assertEquals(revision, store.history(id).size());
        assertEquals(gate, store.load(id).gate());
    }

    @Test
    void refreshReportsArtifactDetailWithoutSupersedingTheGate() throws Exception {
        String id = atLandGate();
        WorkGate gate = store.load(id).gate();
        int revision = store.history(id).size();
        addUnusedMapping();
        stubArtifact(71, 57001, "TEST-edited");
        given().contentType("application/json").body(new WorkGateResource.Revision(gate.version(), "TEST-refresh", null))
                .post("/api/approvals/" + gate.id() + "/refresh-land").then().statusCode(409)
                .body("reason", is(WorkGateEvidence.ARTIFACTS)).body("detail", is("specification_changed"));
        assertEquals(revision, store.history(id).size());
        assertEquals(gate, store.load(id).gate());
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void viewerCannotRefreshLand() throws Exception {
        String id = atLandGate();
        WorkGate gate = store.load(id).gate();
        int revision = store.history(id).size();
        given().contentType("application/json").body(new WorkGateResource.Revision(gate.version(), "TEST-viewer", null))
                .post("/api/approvals/" + gate.id() + "/refresh-land").then().statusCode(403);
        assertEquals(revision, store.history(id).size());
        assertEquals(gate, store.load(id).gate());
    }

    enum Change { POLICY_EDIT, AUTHORITY, LABEL, ACTOR }

    @ParameterizedTest @EnumSource(Change.class)
    void scannedInitialDecisionComparesWithItsOpening(Change change) throws Exception {
        if (change == Change.ACTOR) allowAnotherActor();
        String id = atLandGate();
        afterScan(id, change);
    }

    @ParameterizedTest @EnumSource(Change.class)
    void scannedRetryComparesWithItsOwnOpening(Change change) throws Exception {
        if (change == Change.ACTOR) allowAnotherActor();
        // Resolving a thread would delay the hand-off until the next branch-rule check.
        reviewFindings = List.of();
        threadsAre();
        String id = approved();
        openAt(HEAD, "blocked", null);
        land.drain();
        handed(id, "land_blocked");
        assertEquals(200, control.retryLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                "TEST-admin", "TEST-retry")).status());
        assertEquals("LAND_RETRY_REQUESTED", store.load(id).milestone());
        afterScan(id, change);
    }

    private void afterScan(String id, Change change) throws Exception {
        WorkItemEvent opening = store.load(id);
        String reason = switch (change) {
            case POLICY_EDIT -> { addUnusedMapping(); yield POLICY; }
            case AUTHORITY -> { allowAnotherActor(); yield "authority_changed_requires_new_decision"; }
            case LABEL, ACTOR -> { relabel(change); yield "labels_changed_requires_new_decision"; }
        };
        observedAgain(id);
        WorkItemEvent scanned = store.load(id);
        assertEquals(opening.gate(), scanned.gate());
        openAt(HEAD, "clean", "success");
        int size = store.history(id).size();
        assertPreview(opening, reason, size);
        WorkItemTransitions.Outcome result = answer(opening.gate());
        assertEquals(409, result.status());
        assertEquals(reason, result.reason());
        assertEquals(size + 2, store.history(id).size());
        WorkItemEvent fresh = replacement(scanned, reason);
        assertEquals(scanned.policy(), fresh.policy());
        assertEquals(scanned.authority(), fresh.gate().authority());
        assertEquals(scanned.policyRevision(), fresh.gate().policyRevision());
        assertEquals(0, merges());
    }

    private void assertPreview(WorkItemEvent opening, String reason, int size) throws Exception {
        String id = opening.workItemId();
        long effects = count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id);
        for (int read = 0; read < 2; read++) {
            given().queryParam("item", id).get("/api/approvals").then().statusCode(200)
                    .body("[0].freshness.gateId", is(opening.gate().id().toString()))
                    .body("[0].freshness.changes", org.hamcrest.Matchers.hasItem(reason));
            assertEquals(size, store.history(id).size());
            assertEquals(opening.gate(), store.load(id).gate());
            assertEquals(effects, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
            assertEquals(0, merges());
        }
    }

    @Test
    void aNewClampPrecedesTheActualOpeningRevision() throws Exception {
        String id = atLandGate();
        WorkGate old = store.load(id).gate();
        relabel(Change.LABEL);
        openAt(HEAD, "clean", "success");
        int size = store.history(id).size();
        assertEquals("labels_changed_requires_new_decision", answer(old).reason());
        List<WorkItemEvent> facts = WorkItemTransitions.facts(store.history(id));
        assertEquals(List.of("GATE_SUPERSEDED", "POLICY_CLAMPED", "GATE_OPENED"),
                facts.subList(size, facts.size()).stream().map(WorkItemEvent::milestone).toList());
        assertEquals(size + 3, facts.getLast().gate().itemRevision());
        approve(id);
    }

    private void relabel(Change change) {
        String label = change == Change.LABEL ? "TEST-autonomous-two-runs" : "TEST-autonomous-land";
        ticketLabels(61, label);
        String event = """
                [{"id":161,"event":"labeled","created_at":"2026-09-14T00:00:00Z",
                  "label":{"name":"%s"},"actor":{"id":%s}}]
                """.formatted(label, change == Change.ACTOR ? "900456" : "900123");
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/61/timeline?per_page=100&page=1")).willReturn(okJson(event)));
    }

    private WorkItemTransitions.Outcome answer(WorkGate gate) {
        return transitions.answer(gate.id(), gate.version(), "TEST-old", true, "TEST-note", "TEST-land-admin");
    }

    @Test
    void twoOldAnswersHaveOneWinnerAndNeitherApproves() throws Exception {
        String id = atLandGate();
        WorkItemEvent before = store.load(id);
        int size = store.history(id).size();
        addUnusedMapping();
        openAt(HEAD, "clean", "success");
        try (java.util.concurrent.ExecutorService pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Future<WorkItemTransitions.Outcome> first = pool.submit(() -> answer(before.gate()));
            java.util.concurrent.Future<WorkItemTransitions.Outcome> second = pool.submit(() -> answer(before.gate()));
            assertEquals(java.util.Set.of(POLICY, "gate_changed"), java.util.Set.of(first.get().reason(), second.get().reason()));
        }
        assertEquals(size + 2, store.history(id).size());
        replacement(before, POLICY);
        assertEquals(0, merges());
    }
}
