package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.WorkItemEvent.ClosureDelivery;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkClosureTakeoverIT extends WorkDeliveredPlanFixture {
    private static final String URL = "https://forge.example.test/TEST-pull/901";

    private String takeover() throws Exception {
        installReviewer();
        var permits = capturePermits();
        String id = building("autonomous", 286, 4);
        for (int step = 1; step <= 4; step++) passStep(id, Integer.toString(step).repeat(40), "TEST-step-" + step);
        publish(id, 901);
        assertEquals(1, permits.size());
        control.suspend(id, "scm", "TEST-takeover", "900123", "5".repeat(40));
        assertState(store.load(id), "review", "suspended", "human_takeover");
        assertEquals(3, count("""
                SELECT count(*) FROM factory_run r
                JOIN work_run_effect b ON b.run_id=r.run_id AND b.attempt_id=r.work_phase_attempt_id
                JOIN work_phase_attempt a ON a.id=b.attempt_id AND a.generation=b.generation
                JOIN work_run_hold_outbox h ON h.run_id=r.run_id AND h.build_attempt_id=a.id
                WHERE r.work_item_id=? AND r.kind='BUILD' AND r.status='awaiting_delivery'
                  AND r.checkpoint_head IS NOT NULL AND a.phase='build' AND a.state='completed'
                  AND b.state='sent' AND b.ready_processed AND b.result_payload IS NULL
                  AND b.preparation_binding=h.preparation_binding
                """, id));
        return id;
    }

    private void proposal(boolean merged) {
        forge.stubFor(get(urlPathEqualTo(pulls() + "/901")).willReturn(okJson("""
                {"number":901,"html_url":"%s","state":"%s","merged":%s}
                """.formatted(URL, merged ? "closed" : "open", merged))));
    }

    // The last full pass saw the closed ticket while the pull was still open.
    private ObjectNode deferred(String id) throws Exception {
        var closed = ticket().put("id", 50286).put("number", 286).put("state", "closed")
                .put("html_url", store.load(id).issue().link().toString());
        forge.stubFor(get(urlEqualTo(issuePath(286))).willReturn(okJson(closed.toString())));
        String issues = "/repos/" + scope + "/issues";
        forge.stubFor(get(urlPathEqualTo(issues)).withQueryParam("state", equalTo("open")).willReturn(okJson("[]")));
        proposal(false);
        assertTrue(scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
        forge.stubFor(get(urlPathEqualTo(issues)).withQueryParam("state", equalTo("all"))
                .withQueryParam("since", matching(".+")).willReturn(okJson("[]")));
        proposal(true);
        return closed;
    }

    private void incrementalScan() {
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        forge.verify(1, getRequestedFor(urlEqualTo("/repos/" + scope)));
        forge.verify(1, getRequestedFor(urlPathEqualTo("/repos/" + scope + "/issues"))
                .withQueryParam("state", equalTo("all")).withQueryParam("since", matching(".+")));
        forge.verify(1, getRequestedFor(urlEqualTo(issuePath(286))));
        forge.verify(1, getRequestedFor(urlPathEqualTo(pulls() + "/901")));
        assertEquals(4, forge.getAllServeEvents().size());
    }

    // Compare complete rows, including attempts no longer referenced by the current execution.
    private String snapshot(String id) throws SQLException {
        try (var c = dataSource.getConnection(); var ps = c.prepareStatement("""
                SELECT jsonb_build_array(
                    (SELECT jsonb_agg(a ORDER BY a.id) FROM work_phase_attempt a WHERE a.work_item_id=i.id),
                    (SELECT jsonb_agg(r ORDER BY r.run_id) FROM factory_run r WHERE r.work_item_id=i.id),
                    (SELECT jsonb_agg(b ORDER BY b.attempt_id) FROM work_run_effect b WHERE b.work_item_id=i.id),
                    (SELECT jsonb_agg(d ORDER BY d.attempt_id) FROM work_delivery_effect d WHERE d.work_item_id=i.id),
                    (SELECT jsonb_agg(h ORDER BY h.run_id) FROM work_run_hold_outbox h WHERE h.work_item_id=i.id),
                    (SELECT jsonb_agg(t ORDER BY to_jsonb(t)) FROM work_tracker_outbox t WHERE t.work_item_id=i.id))
                FROM work_item i WHERE i.id=?
                """)) {
            ps.setString(1, id);
            try (var rows = ps.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    @Test void emptyDeltaCompletesTakeoverOnceWithoutPublishingOrLanding() throws Exception {
        String id = takeover();
        var closed = deferred(id);
        var before = store.load(id);
        var history = store.history(id);
        var rows = snapshot(id);
        incrementalScan();
        var done = store.load(id);
        assertEquals("completed", done.workflowStatus());
        assertEquals("ticket_closed_externally", done.reason());
        assertEquals("TICKET_CLOSED_EXTERNALLY", done.milestone());
        assertEquals(before.phase(), done.phase());
        assertEquals(before.progress().reserve(false), done.progress());
        assertEquals(before.steps(), done.steps());
        assertNull(done.progress().execution().landing());
        assertEquals(List.of(new ClosureDelivery(901, URL, true)), done.closureDeliveries());
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT slot_reserved", id));
        assertEquals(0, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id));

        assertTrue(scanner.scan(source));
        var notification = signed("900123", closed, "closed");
        assertEquals(id, intake.accept(notification));
        assertEquals(id, intake.accept(notification));
        assertTrue(scanner.scan(source));
        var after = store.history(id);
        assertEquals(history.size() + 1, after.size());
        assertEquals(history, after.subList(0, history.size()));
        assertEquals(1, milestones(id, "TICKET_CLOSED_EXTERNALLY"));
        assertEquals(0, milestones(id, "WORK_ITEM_LANDED"));
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, count("SELECT count(*) FROM work_land_observation WHERE work_item_id=?", id));
        assertEquals(0, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=? AND effect_class='post_land'", id));
        assertEquals(rows, snapshot(id));
        assertEquals(forge.getAllServeEvents().size(), forge.findAll(getRequestedFor(anyUrl())).size());
        forge.verify(1, getRequestedFor(urlPathEqualTo(pulls() + "/901")));
    }

    @Test void heldBuildStillNeedsSettledWorkBeforeTheNextRecheck() throws Exception {
        String id = takeover();
        deferred(id);
        var history = store.history(id);
        String run = heldCommands.getFirst().runId();
        execute("UPDATE factory_run SET status='running' WHERE run_id=?", run);
        blocked(id);
        execute("UPDATE factory_run SET status='awaiting_delivery' WHERE run_id=?", run);
        execute("UPDATE work_run_effect SET ready_processed=false WHERE run_id=?", run);
        blocked(id);
        assertEquals(history, store.history(id));

        // A refused dispatch is settled only with a hold for its unprocessed checkpoint.
        // Another build has a processed checkpoint but no hold yet.
        execute("UPDATE work_run_effect SET state='refused',reason='work_item_invalidated' WHERE run_id=?", run);
        String parked = heldCommands.get(1).runId();
        execute("DELETE FROM work_run_hold_outbox WHERE run_id=?", parked);
        incrementalScan();
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked));
        assertEquals("completed", store.load(id).workflowStatus());
    }

    private void blocked(String id) throws Exception {
        var rows = snapshot(id);
        incrementalScan();
        assertState(store.load(id), "review", "suspended", "human_takeover");
        assertEquals(rows, snapshot(id));
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
    }
}
