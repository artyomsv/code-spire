package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.codespire.orchestrator.work.WorkScanBatch.Purpose;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkScanSkipStateTest extends WorkScanFixture {
    private static final String TITLE = "TEST-original";
    private static final String OTHER = "TEST-neighbor";

    @ParameterizedTest
    @CsvSource({"LISTED,1", "LISTED,2", "RECOVERY,1", "RECOVERY,2", "CLOSURE,1"})
    void aSkipLeavesTheItemAndItsPendingWorkForTheNextPass(Purpose purpose, int refusedRead) throws Exception {
        var ticket = prepareItem(purpose);
        if (purpose == Purpose.LISTED) listsChanged(ticket);
        else listsChanged();
        // The access probe names the refused ticket. A title round cannot repair a hidden neighbor.
        forge.stubFor(get(urlEqualTo(PROBE_LIST)).willReturn(okJson(array(ticket).toString())));
        forge.stubFor(get(urlEqualTo(path(62))).willReturn(aResponse().withStatus(503)));
        refuse(ticket, refusedRead);
        verifySkip(purpose, refusedRead);
        verifyRestoration(purpose, ticket);
    }

    private ObjectNode prepareItem(Purpose purpose) throws Exception {
        var ticket = labelled(61).put("title", TITLE);
        var neighbor = labelled(62).put("title", OTHER);
        answers(61, ticket);
        answers(62, neighbor);
        lists(ticket, neighbor);
        assertTrue(scanner.scan(source));
        String item = id(61);
        if (purpose == Purpose.RECOVERY) {
            stop(item);
        } else {
            // Preparation owns the item, so a real close leaves a recheck for its generation.
            var closed = ticket.deepCopy().put("state", "closed");
            answers(61, closed);
            listsChanged(closed);
            assertTrue(scanner.scan(source));
            assertEquals(1, pendingClosures(item));
        }
        return ticket;
    }

    private void verifySkip(Purpose purpose, int refusedRead) throws Exception {
        String item = id(61);
        var history = store.history(item);
        var state = store.load(item);
        assertEquals(purpose == Purpose.RECOVERY, WorkScanRecovery.isStopped(state));
        var before = projection(item);
        var watermark = time("scan_watermark");
        assertVisible(TITLE);
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertEquals(refusedRead, reads(path(61)));
        assertEquals(refusedRead - 1, reads(path(61) + "/timeline?per_page=100&page=1"));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals("healthy", sources.get(source).orElseThrow().health());
        if (purpose == Purpose.RECOVERY) assertTrue(time("scan_watermark").isAfter(watermark));
        else assertEquals(watermark, time("scan_watermark"));
        assertEquals(history, store.history(item));
        assertEquals(state, store.load(item));
        assertEquals(before, projection(item));
        assertVisible(null);
    }

    private void verifyRestoration(Purpose purpose, ObjectNode ticket) throws Exception {
        String item = id(61);
        answers(61, ticket.put("title", "TEST-restored").put("updated_at", "2026-09-14T12:00:00Z"));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(purpose == Purpose.CLOSURE ? 1 : 2, reads(path(61)));
        assertEquals(0, pendingClosures(item));
        assertFalse(WorkScanRecovery.isStopped(store.load(item)));
        assertVisible("TEST-restored");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void partialIntakeCannotAdmitNewWork(int refusedRead) throws Exception {
        var ticket = labelled(61);
        lists(ticket);
        refuse(ticket, refusedRead);
        assertTrue(scanner.scan(source));
        assertEquals(refusedRead, reads(path(61)));
        assertEquals(0, count("SELECT count(*) FROM work_item WHERE id=?", id(61)));
        assertTrue(store.history(id(61)).isEmpty());
        assertNull(time("scan_watermark"));

        answers(61, ticket);
        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(61)));
    }

    private void refuse(ObjectNode ticket, int read) {
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(read == 1 ? 404 : 410)));
        if (read == 2) {
            var partial = ticket.deepCopy().put("title", "TEST-partial").put("updated_at", "2026-09-15T12:00:00Z");
            partial.withArray("labels").addObject().put("name", "TEST-unconfirmed");
            forge.stubFor(get(urlEqualTo(path(61))).inScenario("TEST-partial").whenScenarioStateIs(Scenario.STARTED)
                    .willSetStateTo("TEST-refused").willReturn(okJson(partial.toString())));
        }
    }

    private long pendingClosures(String item) throws SQLException {
        return count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", item);
    }

    // Compare the stored ciphertext even while access rules suppress the labels and title.
    private String projection(String item) throws SQLException {
        try (var c = dataSource.getConnection(); var ps = c.prepareStatement("""
                SELECT jsonb_build_array(w.revision,w.generation,w.workflow_status,w.reason,w.left_out,w.title,w.labels,
                                         r.token,o.token,d.token,
                                         (SELECT count(*) FROM work_item_delivery WHERE work_item_id=w.id))
                  FROM work_item w
                  LEFT JOIN work_closure_recheck r ON r.work_item_id=w.id AND r.generation=w.generation
                  LEFT JOIN work_ticket_open_observation o ON o.work_item_id=w.id
                  LEFT JOIN work_ticket_close_observation d ON d.work_item_id=w.id
                 WHERE w.id=?
                """)) {
            ps.setString(1, item);
            try (var rows = ps.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private void assertVisible(String title) throws SQLException {
        String item = id(61);
        String other = id(62);
        var ids = List.of(item, other);
        try (var c = dataSource.getConnection()) {
            assertEquals(title == null ? Map.of(other, OTHER) : Map.of(item, title, other, OTHER), titles.read(c, ids));
            assertEquals(title == null ? Map.of(other, Set.of(LABEL)) : Map.of(item, Set.of(LABEL), other, Set.of(LABEL)),
                    titles.labels(c, ids));
        }
    }
}
