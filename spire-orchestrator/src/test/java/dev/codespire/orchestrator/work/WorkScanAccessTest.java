package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkScanAccessTest extends WorkScanFixture {
    /** Include the whole queue, even the delivery positions and the failure counts of tickets behind the first. */
    private String checkpoint() throws SQLException {
        try (var c = dataSource.getConnection(); var ps = c.prepareStatement("""
                SELECT jsonb_build_array(s.scan_batch,s.scan_cursor,s.scan_next_cursor,
                    (SELECT jsonb_agg(p ORDER BY p.position) FROM work_scan_candidate p WHERE p.source_id=s.id),
                    (SELECT jsonb_agg(t.issue_id ORDER BY t.issue_id) FROM work_scan_seen t WHERE t.source_id=s.id))
                FROM work_source s WHERE s.id=?
                """)) {
            ps.setObject(1, source);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private void refused(String before) throws SQLException {
        scanWithoutSkip();
        assertEquals("scan_unavailable", sources.get(source).orElseThrow().health());
        assertEquals(before, checkpoint());
    }

    private void scanWithoutSkip() {
        var batch = Logger.getLogger(WorkScanBatch.class.getName());
        var scans = Logger.getLogger(WorkSourceScanner.class.getName());
        var messages = new CopyOnWriteArrayList<String>();
        var capture = new Handler() {
            @Override public void publish(LogRecord record) { messages.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        batch.addHandler(capture);
        var previous = scans.getLevel();
        scans.setLevel(java.util.logging.Level.FINE);
        scans.addHandler(capture);
        try {
            assertFalse(scanner.scan(source));
        } finally {
            batch.removeHandler(capture);
            scans.removeHandler(capture);
            scans.setLevel(previous);
        }
        assertEquals(1, messages.size(), "only the source warning is expected");
        assertTrue(messages.getFirst().contains("scan_unavailable"));
    }

    @Test
    void aNewRepositoryAtTheOldNameCannotConfirmASkip() throws Exception {
        lists(labelled(61));
        executeWith("UPDATE work_source SET scan_spent=?,scan_spent_since=now() WHERE id=?",
                WorkScanWaits.scanShare(dev.codespire.worksource.WorkSourceType.GITHUB) - 2, source);
        assertTrue(scanner.scan(source));
        String before = checkpoint();
        execute("UPDATE work_source SET scan_resume_at=NULL,scan_spent_since=now()-interval '6 minutes' WHERE id=?", source);
        lists(); // The replacement repository is readable by name.
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(404)));
        forge.stubFor(get(urlEqualTo(PROBE_LIST)).willReturn(aResponse().withStatus(404)));
        forge.resetRequests();

        refused(before);
        assertEquals(0, reads(list(1)));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(2, forge.getAllServeEvents().size());
    }

    @Test
    void aTemporaryTicketFailureUsesOneTryAndSucceedsOnRetry() throws Exception {
        lists(labelled(61));
        var outage = forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(503)));
        forge.resetRequests();
        assertFalse(scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=1", source));
        assertEquals(1, reads(path(61)));
        forge.removeStub(outage);
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(list(1)));
        assertNotNull(store.load(id(61)));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
    }

    @Test
    void aSecondRefusalOnTheRecoveryClientNeedsItsOwnCheck() throws Exception {
        lists(labelled(61), labelled(62));
        assertTrue(scanner.scan(source));
        stop(id(61));
        stop(id(62));
        listsChanged();
        var denied = forge.stubFor(get(urlPathMatching("/repos/" + scope + "/issues/6[12]")).willReturn(aResponse().withStatus(403)));
        long spent = count("SELECT scan_spent FROM work_source WHERE id=?", source);
        forge.resetRequests();

        // The first general denial follows ordinary recovery policy. The second has no list answer.
        assertFalse(scanner.scan(source));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(2, reads(path(61)) + reads(path(62)));
        assertEquals(5, forge.getAllServeEvents().size());
        assertEquals(spent + 5, count("SELECT scan_spent FROM work_source WHERE id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND stopped AND failures=0", source));
        String before = checkpoint();
        var outage = forge.stubFor(get(urlEqualTo(PROBE_LIST)).willReturn(aResponse().withStatus(503)));
        refused(before);
        assertEquals(2, reads(PROBE_LIST));
        assertEquals(spent + 8, count("SELECT scan_spent FROM work_source WHERE id=?", source));

        forge.removeStub(denied);
        forge.removeStub(outage);
        assertTrue(scanner.scan(source));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
    }

    @Test
    void aRefusedSourceKeepsThePageIncludingAnEarlierFailedTicket() throws Exception {
        stagePartiallyFailedPage();
        String before = checkpoint();

        forge.resetRequests();
        var repositoryRefusal = forge.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(aResponse().withStatus(403)));
        refused(before);
        forge.removeStub(repositoryRefusal);
        assertEquals(0, reads(path(62)));

        var ticket = forge.stubFor(get(urlEqualTo(path(62))).willReturn(aResponse().withStatus(404)));
        var probe = forge.stubFor(get(urlEqualTo(PROBE_LIST)).willReturn(aResponse().withStatus(410)));
        for (int attempt = 0; attempt < 3; attempt++) refused(before);
        assertEquals(3, reads(path(62)));
        assertEquals(3, reads(PROBE_LIST));
        assertEquals(0, reads(list(2)));
        assertEquals(0, reads(path(61)));

        forge.removeStub(ticket);
        forge.removeStub(probe);
        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(61)));
        assertNotNull(store.load(id(62)));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_cursor='3' AND scan_batch IS NULL AND health='healthy'", source));
    }

    private void stagePartiallyFailedPage() throws Exception {
        listsWithNext(1, labelled(60));
        listsWithNext(2, labelled(61), labelled(62));
        assertTrue(scanner.scan(source));
        var outage = forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(503)));
        assertFalse(scanner.scan(source));
        forge.removeStub(outage);
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_cursor='2' AND scan_next_cursor='3'", source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
        assertEquals(2, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=1", source));
    }

    @Test
    void aRefusedProbeStopsBeforeDiscardingRecoveryWork() throws Exception {
        lists(labelled(61), labelled(62));
        assertTrue(scanner.scan(source));
        stop(id(61));
        stop(id(62));
        listsChanged();
        var ticket = forge.stubFor(get(urlPathMatching("/repos/" + scope + "/issues/6[12]")).willReturn(aResponse().withStatus(410)));
        var probe = forge.stubFor(get(urlEqualTo(PROBE_LIST)).willReturn(aResponse().withStatus(403)));
        forge.resetRequests();

        scanWithoutSkip();
        assertEquals(2, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND stopped AND failures=0", source));
        String before = checkpoint();
        refused(before);
        refused(before);
        assertEquals(3, reads(PROBE_LIST));
        assertEquals(3, reads(path(61)) + reads(path(62)));

        forge.removeStub(ticket);
        forge.removeStub(probe);
        assertTrue(scanner.scan(source));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals("healthy", sources.get(source).orElseThrow().health());
    }
}
