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
    void completedAndRetiredItemsKeepTheirExistingHistory() throws Exception {
        for (String status : List.of("completed", "retired")) {
            String id = admit("autonomous", "completed".equals(status) ? 81 : 82);
            WorkItemEvent item = store.load(id);
            append(WorkItemLifecycle.state(item, status, "TEST-ended", "TEST-ended", null, item.progress().reserve(false)));
            int revision = store.history(id).size();
            stop(id).statusCode(409).body("reason", is("work_item_stop_unavailable"));
            assertEquals(revision, store.history(id).size());
            assertEquals(status, store.load(id).workflowStatus());
            assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        }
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
