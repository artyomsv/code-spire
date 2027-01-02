package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSourceType;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkScanSkipTest extends WorkScanFixture {
    @Inject WorkScanBatch batch;

    private void leaveRequests(int remaining) throws SQLException {
        executeWith("UPDATE work_source SET scan_spent=?,scan_spent_since=now() WHERE id=?",
                WorkScanWaits.scanShare(WorkSourceType.GITHUB) - remaining, source);
    }

    private void refuse(int status) {
        forge.stubFor(get(urlEqualTo(path(61))).willReturn(aResponse().withStatus(status)
                .withBody("TEST-work-token TEST-remote-title-secret TEST-private-response")));
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 410})
    void oneRefusalLeavesOnlyTheNeighborAndTheNextPageSkipsTheDuplicate(int status) throws Exception {
        var first = labelled(61);
        listsWithNext(1, first, labelled(62));
        forge.stubFor(get(urlEqualTo(list(2))).willReturn(okJson(array(first, labelled(63)).toString())));
        refuse(status);
        leaveRequests(4); // Open, list, fetch and probe.
        forge.resetRequests();

        try (var log = new ScanLog()) {
            verifyBudgetPause();
            verifyRemainingPages();
            assertEquals(List.of(message(status)), log.messages);
        }
    }

    private void verifyBudgetPause() throws Exception {
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(list(1)));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(1, reads(path(61)));
        assertEquals(0, reads(path(62)));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_incomplete AND scan_batch IS NOT NULL"
                + " AND scan_cursor IS NULL AND scan_next_cursor='2' AND scan_resume_at>now()", source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_seen WHERE source_id=? AND issue_id='50061'", source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals("50062", batch.next(sources.get(source).orElseThrow()).issue().ref().issueId());
        assertFalse(scanner.scan(source));
        assertEquals(4, forge.getAllServeEvents().size());
    }

    private void verifyRemainingPages() throws Exception {
        execute("UPDATE work_source SET scan_resume_at=NULL,scan_spent_since=now()-interval '6 minutes' WHERE id=?", source);
        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(62)));
        assertEquals(0, reads(list(2)));
        assertEquals("2", sources.get(source).orElseThrow().cursor());
        assertEquals(2, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));

        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(63)));
        assertNull(store.load(id(61)));
        assertEquals(1, reads(path(61)));
        assertEquals(0, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_cursor IS NULL AND scan_batch IS NULL"
                + " AND scan_next_cursor IS NULL AND health='healthy' AND NOT scan_requested", source));
        assertNull(time("scan_watermark"));
        assertNull(time("scan_full_at"));
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 410})
    void anEmptyProbeConfirmsTheLastCandidateAndAdvancesTheCursor(int status) throws Exception {
        listsWithNext(1);
        listsWithNext(2, labelled(60), labelled(61));
        assertTrue(scanner.scan(source));
        lists();
        refuse(status);
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertNotNull(store.load(id(60)));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(1, reads(path(61)));
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_cursor='3' AND scan_incomplete"
                + " AND scan_batch IS NULL AND scan_next_cursor IS NULL AND health='healthy'", source));
        assertEquals(2, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
    }

    @Test
    void theNextTicketRunsImmediatelyButCannotReuseTheFirstProbe() throws Exception {
        lists(labelled(61), labelled(62), labelled(63));
        refuse(404);
        forge.stubFor(get(urlEqualTo(path(63))).willReturn(aResponse().withStatus(410)));
        forge.resetRequests();

        assertFalse(scanner.scan(source));
        assertNotNull(store.load(id(62)));
        assertEquals(1, reads(list(1)));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(1, reads(path(63)));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND issue_id='50063' AND failures=0", source));
        assertEquals("scan_unavailable", sources.get(source).orElseThrow().health());

        assertTrue(scanner.scan(source));
        assertEquals(2, reads(PROBE_LIST));
        assertEquals(2, reads(path(63)));
        assertEquals("healthy", sources.get(source).orElseThrow().health());
        assertNull(time("scan_watermark"));
    }

    @Test
    void finishingWithASkipStillRechecksAnOmittedTitle() throws Exception {
        lists(labelled(62));
        assertTrue(scanner.scan(source));
        var watermark = time("scan_watermark");
        var full = time("scan_full_at");
        listsChanged(labelled(61));
        refuse(404);
        forge.resetRequests();

        assertTrue(scanner.scan(source));
        assertEquals(1, reads(path(62)));
        assertEquals(watermark, time("scan_watermark"));
        assertEquals(full, time("scan_full_at"));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void aGeneralDenialWithAReadableListStillUsesOrdinaryRetries(int status) throws Exception {
        lists(labelled(61));
        refuse(status);
        assertFalse(scanner.scan(source));
        assertEquals(1, reads(list(1)));
        assertEquals(1, reads(PROBE_LIST));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=1", source));
    }

    @Test
    void onlyTheCommittedCheckpointLogsEvenWhenTheSameAnswerIsReplayed() throws Exception {
        listsWithNext(1, labelled(61), labelled(62));
        leaveRequests(2);
        assertTrue(scanner.scan(source));
        var registered = sources.get(source).orElseThrow();
        var candidate = batch.next(registered);
        long revision = policies.get(repository).revision();
        var check = new WorkSourceScanner.Check(registered, revision, candidate);
        refuse(410);
        var answer = assertInstanceOf(WorkEvidence.class,
                WorkEvidence.intake(() -> sources.client(registered), candidate.issue(), null));

        try (var log = new ScanLog()) {
            verifyStaleChecks(check, answer);
            verifyRollback(check, answer);
            assertTrue(log.messages.isEmpty());

            assertTrue(scanner.handleEvidence(check, null, answer));
            assertFalse(scanner.handleEvidence(check, null, answer));
            assertEquals(List.of(message(410)), log.messages);
            assertEquals(1, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
            assertEquals("50062", batch.next(registered).issue().ref().issueId());
        }
    }

    private void verifyStaleChecks(WorkSourceScanner.Check check, WorkEvidence answer) throws Exception {
        var stale = new WorkSourceScanner.Check(check.source(), check.policyRevision() - 1, check.candidate());
        assertFalse(scanner.handleEvidence(stale, null, answer));
        execute("UPDATE work_source SET scan_cursor='9' WHERE id=?", source);
        assertFalse(scanner.handleEvidence(check, null, answer));
        execute("UPDATE work_source SET scan_cursor=NULL WHERE id=?", source);
        execute("UPDATE work_scan_candidate SET issue_key='71' WHERE source_id=? AND issue_id='50061'", source);
        assertFalse(scanner.handleEvidence(check, null, answer));
        execute("UPDATE work_scan_candidate SET issue_key='61' WHERE source_id=? AND issue_id='50061'", source);
    }

    private void verifyRollback(WorkSourceScanner.Check check, WorkEvidence answer) throws Exception {
        var broken = new WorkSourceScanner();
        broken.dataSource = dataSource;
        broken.sources = sources;
        broken.policies = policies;
        var failingBatch = new FailingBatch();
        broken.batch = failingBatch;
        assertThrows(RuntimeException.class, () -> broken.handleEvidence(check, null, answer));
        assertTrue(failingBatch.removed);
        assertEquals(check.candidate(), batch.next(check.source()));
        assertEquals(2, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=0", source));
        assertEquals(0, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
        assertEquals(0, count("SELECT count(*) FROM work_source WHERE id=? AND scan_incomplete", source));
    }

    private static final class FailingBatch extends WorkScanBatch {
        boolean removed;

        @Override void done(Connection c, WorkSourceRegistry.Source current, Candidate row) throws SQLException {
            super.done(c, current, row);
            removed = true;
            throw new SQLException("TEST-private-checkpoint-error");
        }

        @Override void setAside(WorkSourceRegistry.Source current, Candidate row) {
            fail("A failed checkpoint cannot spend a ticket retry");
        }
    }

    private String message(int status) {
        return "Work source " + source + " skipped a scan candidate: ticket returned HTTP " + status;
    }

    private static final class ScanLog extends Handler implements AutoCloseable {
        private final Logger logger = Logger.getLogger(WorkSourceScanner.class.getName());
        private final List<String> messages = new CopyOnWriteArrayList<>();

        private final java.util.logging.Level previous = logger.getLevel();

        ScanLog() {
            logger.setLevel(java.util.logging.Level.FINE);
            logger.addHandler(this);
        }

        @Override public void publish(LogRecord line) {
            assertEquals(java.util.logging.Level.FINE.intValue(), line.getLevel().intValue());
            String message = line instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : line.getMessage();
            messages.add(message + (line.getThrown() == null ? "" : " " + line.getThrown()));
        }

        @Override public void flush() {}
        @Override public void close() { logger.removeHandler(this); logger.setLevel(previous); }
    }
}
