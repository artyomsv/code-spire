package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkRunBinding;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-stop-admin", roles = "spire-admin")
class WorkItemStopIT extends WorkVerifyGateFixture {
    @Inject WorkItemControl control;

    private ValidatableResponse post(String id, Object input) {
        return given().contentType("application/json").body(input).post("/api/work-items/" + id + "/stop-land").then();
    }

    private ValidatableResponse stop(String id) {
        return post(id, Map.of("expectedRevision", store.history(id).size(), "note", "TEST-stop"));
    }

    private void unchanged(WorkItemEvent before, int revision) throws Exception {
        String id = before.workItemId();
        assertEquals(revision, store.history(id).size());
        assertEquals(before, store.load(id));
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND slot_reserved", id));
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='OPEN' AND version=?",
                before.gate().id(), before.gate().version()));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void viewerCannotStop() throws Exception {
        WorkItemEvent item = openFailed();
        int revision = store.history(item.workItemId()).size();
        stop(item.workItemId()).statusCode(403);
        unchanged(item, revision);
    }

    @Test
    void missingMalformedAndStaleCommandsLeaveTheGateAndRunAlone() throws Exception {
        WorkItemEvent item = openFailed();
        String id = item.workItemId();
        int revision = store.history(id).size();
        post(id, "null").statusCode(400);
        post(id, Map.of("note", "TEST-stop")).statusCode(400);
        post(id, Map.of("expectedRevision", revision)).statusCode(400);
        for (Object invalid : List.of(" ", 42, false))
            post(id, Map.of("expectedRevision", revision, "note", invalid)).statusCode(400);
        for (Object invalid : List.of(0, -1, revision + 0.5, String.valueOf(revision), false))
            post(id, Map.of("expectedRevision", invalid, "note", "TEST-stop")).statusCode(400);
        post(id, Map.of("expectedRevision", revision - 1, "note", "TEST-stop"))
                .statusCode(409).body("reason", is("work_item_changed"));
        post("work-v1-" + "0".repeat(64), Map.of("expectedRevision", 1, "note", "TEST-stop")).statusCode(404);
        post("TEST-invalid", Map.of("expectedRevision", 1, "note", "TEST-stop")).statusCode(400);
        unchanged(item, revision);
    }

    @Test
    void oneConcurrentStopCommitsAndARepeatAtTheNewRevisionIsRefused() throws Exception {
        WorkItemEvent item = openUnverified();
        String id = item.workItemId();
        int revision = store.history(id).size();
        unchanged(item, revision);
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Integer> stop = () -> {
            start.await(10, TimeUnit.SECONDS);
            return control.stopLand(new WorkItemControl.LandRequest(id, revision, "TEST-admin", "TEST-stop")).status();
        };
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> first = pool.submit(stop);
            Future<Integer> second = pool.submit(stop);
            assertEquals(Set.of(200, 409), Set.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)));
        }
        stop(id).statusCode(409).body("reason", is("work_item_stop_unavailable"));
        assertEquals(revision + 1, store.history(id).size());
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT slot_reserved AND workflow_status='stopped'", id));
        assertEquals(0, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id));
        assertBoundHolds(id);
    }

    private void assertBoundHolds(String id) throws Exception {
        assertFalse(heldCommands.isEmpty());
        assertEquals(heldCommands.size(), count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        for (RunCommand.ExecuteWorkRun command : heldCommands) {
            WorkRunBinding work = command.work();
            assertEquals(1, count("""
                    SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=? AND generation=?
                    AND run_id=? AND build_attempt_id=? AND preparation_binding=?
                    """, id, work.generation(), command.runId(), work.buildAttemptId(), work.preparationBinding()));
        }
    }

    @Test
    void completedItemsKeepTheirExistingHistory() throws Exception {
        String id = admit("autonomous", 81);
        WorkItemEvent item = store.load(id);
        append(WorkItemLifecycle.state(item, "completed", "TEST-ended", "TEST-ended", null, item.progress().reserve(false)));
        int revision = store.history(id).size();
        stop(id).statusCode(409).body("reason", is("work_item_stop_unavailable"));
        assertEquals(revision, store.history(id).size());
        assertEquals("completed", store.load(id).workflowStatus());
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
    }

    @Test void deletedIssueStaysRetiredAfterStop() throws Exception {
        stoppedRetirement("deleted", "Confirmed issue deletion");
    }

    @Test void transferredIssueStaysRetiredAfterStop() throws Exception {
        stoppedRetirement("transferred", "Confirmed issue transfer");
    }

    private void stoppedRetirement(String action, String evidence) throws Exception {
        assertEquals(itemId, intake.accept(signed("900123")));
        var row = sources.get(source).orElseThrow();
        var observed = WorkEvidence.collect(() -> sources.client(row), issue, null);
        assertNull(observed.failure());
        var prepared = preparation("TEST-admin");
        var beforeRetirement = transitions.observe(store.load(itemId));
        assertEquals(itemId, intake.accept(signed("900123", action)));
        assertEquals("retired", store.load(itemId).workflowStatus());
        forge.resetRequests();
        stop(itemId).statusCode(200);
        var view = resource.get(itemId);
        assertEquals("stopped", view.workflowStatus());
        var events = view.events();
        var retirement = events.get(events.size() - 2);
        assertEquals("WORK_ITEM_RETIRED", retirement.type());
        assertEquals(evidence, retirement.note());
        assertEquals("WORK_ITEM_STOPPED", events.getLast().type());
        assertEquals("TEST-stop-admin", events.getLast().operator());
        assertEquals("TEST-stop", events.getLast().note());
        assertEquals(retirement.generation(), view.generation());

        String url = "/api/work-items/" + itemId;
        for (var command : List.of(new WorkItemResource.Resume(view.revision(), false),
                new WorkItemResource.Resume(view.revision(), true),
                new WorkItemResource.Resume(view.revision(), true, null, true))) {
            given().contentType("application/json").body(command).post(url + "/resume").then().statusCode(409);
        }
        given().contentType("application/json").queryParam("expectedRevision", view.revision())
                .post(url + "/preparation/compose").then().statusCode(409).body("reason", is("preparation_unavailable"));
        // Also exercise the locked decision directly with evidence captured before retirement.
        assertEquals("readmission_unavailable", transitions.advance(itemId, view.revision(), beforeRetirement, true, null).reason());
        assertEquals("preparation_unavailable", transitions.prepare(itemId, view.revision(), prepared).reason());
        assertEquals(itemId, intake.accept(signed("900123")));
        control.retire(itemId, "TEST-late-retirement", "TEST-duplicate");
        assertTrue(forge.getAllServeEvents().isEmpty());

        // A read begun before retirement and two stale listings after it must all leave the same stream.
        store.reconcile(row, policies.get(repository).revision(), observed, "TEST-in-flight");
        String listing = "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=1";
        forge.stubFor(get(urlEqualTo(listing)).willReturn(okJson(mapper.createArrayNode().add(ticket()).toString())));
        assertTrue(scanner.scan(source));
        assertTrue(scanner.scan(source));
        forge.verify(2, getRequestedFor(urlEqualTo(listing)));
        forge.verify(0, getRequestedFor(urlEqualTo(path)));
        assertEquals(events, resource.get(itemId).events());
    }

    @Test void ordinaryStopStillAllowsExplicitReadmission() throws Exception {
        String id = admit("autonomous", 82);
        long generation = store.load(id).generation();
        stop(id).statusCode(200);
        given().contentType("application/json").body(new WorkItemResource.Resume(store.history(id).size(), true))
                .post("/api/work-items/" + id + "/resume").then().statusCode(200);
        assertEquals(generation + 1, store.load(id).generation());
    }

    @Test
    void pendingBuildIsRefusedWithoutCreatingAHoldForAnUnboundRun() throws Exception {
        String id = admit("autonomous", 83);
        register(id);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='pending'", id));
        stop(id).statusCode(200);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='refused'", id));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
    }

    @Test
    void intakeWithoutAnAttemptCannotBeRestartedByPreparation() throws Exception {
        String id = admit("autonomous", 85);
        stop(id).statusCode(200);
        var outcome = transitions.prepare(id, store.history(id).size(), preparation("TEST-admin"));
        assertEquals("explicit_readmission_required", outcome.reason());
        dispatcher.drain();
        assertTrue(heldCommands.isEmpty());
    }

    @Test
    void stopBetweenBuildClaimAndSendSurvivesRecoveryAndTakeover() throws Exception {
        String id = admit("autonomous", 86);
        register(id);
        stopBeforeSend(control, WorkDispatch.Kind.BUILD);
        dispatcher.drain();
        var item = store.load(id);
        assertEquals("stopped", item.workflowStatus());
        control.suspend(id, "tracker", "TEST-late", "900123", null);
        dispatcher.dispatch(item.progress().attemptId());
        dispatcher.drain();
        assertEquals(item, store.load(id));
        assertTrue(heldCommands.isEmpty());
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='refused'", id));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE work_item_id=? AND status='cancelled'", id));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
    }

    @Test
    void stoppedBuildCountsLateUsageAndHoldsALateAssociationOnce() throws Exception {
        String id = admit("autonomous", 87);
        register(id);
        dispatcher.drain();
        var command = heldCommands.getLast();
        stop(id).statusCode(200);
        // Reproduce a binding first visible to the inbox after the hold scan.
        execute("DELETE FROM work_run_hold_outbox WHERE work_item_id=?", id);
        saga.on(new RunResult.RunStarted(command.runId(), "TEST-late"));
        assertBoundHolds(id);
        var ready = new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40),
                List.of("TEST-file"), Map.of("INPUT", 7L), 9);
        saga.on(ready);
        saga.on(ready);
        verifier.drain();
        assertTrue(verifies.isEmpty());
        assertEquals(1, store.load(id).progress().calls());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertBoundHolds(id);
    }

    @Test
    void stopAfterVerifyClaimPreventsDispatch() throws Exception {
        String id = verifying();
        stopBeforeSend(control, WorkDispatch.Kind.VERIFY);
        verifier.drain();
        verifier.drain();
        assertTrue(verifies.isEmpty());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=? AND state='refused'", id));
    }

    @Test
    void verifySentBeforeStopCanOnlyReportItsTimeOnce() throws Exception {
        String id = verifying();
        verifier.drain();
        long wall = store.load(id).progress().wallSeconds();
        stop(id).statusCode(200);
        var result = passed(verifies.getLast());
        verifyResults.apply(result);
        verifyResults.apply(result);
        verifyResults.recover();
        assertEquals(wall + 1, store.load(id).progress().wallSeconds());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?", id));
    }

    private String verifying() throws Exception {
        String id = admit("autonomous", 84);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40),
                List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        return id;
    }

    @Test
    void stopRefusesPendingVerification() throws Exception {
        String id = verifying();
        String sql = "SELECT count(*) FROM work_verify_effect WHERE work_item_id=? AND state=?";
        assertEquals(1, count(sql, id, "pending"));
        stop(id).statusCode(200);
        assertEquals(1, count(sql, id, "refused"));
        assertBoundHolds(id);
    }

    @Test
    void stopRefusesPendingPublication() throws Exception {
        String id = verifying();
        verifyPassed(id);
        String sql = "SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND state=?";
        assertEquals(1, count(sql, id, "pending"));
        stop(id).statusCode(200);
        assertEquals(1, count(sql, id, "refused"));
        assertBoundHolds(id);
    }
}
