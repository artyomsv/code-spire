package dev.codespire.orchestrator.work;

import dev.codespire.worksource.*;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.logging.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkSourceScanWarningTest extends WorkFixture {
    private static final String CURSOR = "TEST-private-cursor";
    private static final String PRIVATE = "TEST-ticket TEST-user@example.invalid Bearer TEST-work-token " + SECRET;
    private static final String UNKNOWN = WorkSourceScanner.UNKNOWN_FAILURE;

    @jakarta.inject.Inject WorkTitleAccess access;
    @jakarta.inject.Inject WorkScanWaits waits;
    @jakarta.inject.Inject WorkIdleItems idle;
    @jakarta.inject.Inject WorkScanBatch batch;
    @jakarta.inject.Inject WorkScanRecovery recovery;
    @jakarta.inject.Inject WorkTicketClosure closure;

    @Test void reportsOnlyTheSafeReasonFromTheCandidateTask() throws Exception {
        WorkSourceException safe = new WorkSourceException("TEST-pagination rejected");
        safe.initCause(new IllegalStateException(PRIVATE));
        failed(() -> { throw safe; }, "Candidate retrieval failed: TEST-pagination rejected");
    }

    @Test void ignoresUntrustedExceptionText() throws Exception {
        failed(() -> { throw new IllegalStateException(PRIVATE); }, UNKNOWN);
    }

    @Test void anUnexpectedFailureKeepsItsStackFramesAndNothingElse() throws Exception {
        IllegalStateException original = new IllegalStateException(PRIVATE, new RuntimeException(PRIVATE));
        original.addSuppressed(new RuntimeException(PRIVATE));
        Throwable thrown = failed(() -> { throw original; }, UNKNOWN).thrown();
        assertInstanceOf(WorkSourceScanner.UnexpectedCandidateFailure.class, thrown);
        assertArrayEquals(original.getStackTrace(), thrown.getStackTrace());
        assertNull(thrown.getCause());
        assertEquals(0, thrown.getSuppressed().length);
        assertTrue(thrown.getMessage().contains(IllegalStateException.class.getName()));
    }

    @Test void anInterruptedWaitRestoresTheScannerThreadsFlag() throws Exception {
        WorkSourceScanner interrupted = new WorkSourceScanner() {
            @Override WorkPage<WorkSource.ListedIssue> awaitCandidates(Future<WorkPage<WorkSource.ListedIssue>> task)
                    throws InterruptedException {
                throw new InterruptedException(PRIVATE);
            }
        };
        configure(interrupted, () -> new WorkPage<>(List.of(), null));
        Scan result = assertUnavailable(interrupted, "Candidate retrieval interrupted");
        assertTrue(result.interrupted());
        assertNull(result.records().getFirst().getThrown());
    }

    @Test void blankAdapterReasonUsesTheFallback() throws Exception {
        failed(() -> { throw new WorkSourceException("  "); }, UNKNOWN);
    }

    @Test void missingAdapterReasonUsesTheFallback() throws Exception {
        failed(() -> { throw new WorkSourceException(null); }, UNKNOWN);
    }

    @Test void interruptedWorkerHasASpecificReason() throws Exception {
        WorkSourceScanner interrupted = new WorkSourceScanner() {
            @Override WorkPage<WorkSource.ListedIssue> awaitCandidates(Future<WorkPage<WorkSource.ListedIssue>> task)
                    throws ExecutionException {
                throw new ExecutionException(new InterruptedException(PRIVATE));
            }
        };
        configure(interrupted, () -> new WorkPage<>(List.of(), null));
        assertFalse(assertUnavailable(interrupted, "Candidate retrieval interrupted").interrupted());
    }

    @Test void messageLessTimeoutHasASpecificReason() throws Exception {
        WorkSourceScanner timedOut = new WorkSourceScanner() {
            @Override WorkPage<WorkSource.ListedIssue> awaitCandidates(Future<WorkPage<WorkSource.ListedIssue>> task)
                    throws TimeoutException {
                throw new TimeoutException();
            }
        };
        configure(timedOut, () -> new WorkPage<>(List.of(), null));
        assertUnavailable(timedOut, "Candidate retrieval timed out");
    }

    @Test void oversizedPageIsRejectedBeforeStaging() throws Exception {
        failed(() -> new WorkPage<>(Collections.nCopies(101, issue), null), "Candidate page exceeds 100 items");
        assertEquals(0, pendingCount());
    }

    @Test void repeatedCursorIsRejectedEvenWithNoItems() throws Exception {
        failed(() -> new WorkPage<>(List.of(), CURSOR), "Candidate page repeated the current cursor");
    }

    @Test void failedEvidenceNamesTheCodeAndRetainsTheCandidate() throws Exception {
        failed(() -> new WorkPage<>(List.of(issue), "TEST-next"), "Evidence collection failed: issue_identity_changed");
        assertEquals(1, pendingCount());
    }

    @Test void aRefusalWithoutAListCheckKeepsTheCandidate() throws Exception {
        WorkSourceScanner subject = new WorkSourceScanner();
        configureClient(subject, () -> new Client(() -> new WorkPage<>(List.of(issue), "TEST-next"),
                new WorkSource.Fetch.Unavailable(PRIVATE, WorkSource.Fetch.Refusal.NOT_FOUND, null)));
        assertUnavailable(subject, "did not confirm access");
        assertEquals(3, count("SELECT scan_spent FROM work_source WHERE id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND position=0 AND failures=0", source));
    }

    @Test void aProbeThatOutlivesTheObservationCannotAdvanceTheBatch() throws Exception {
        WorkSourceScanner subject = new WorkSourceScanner();
        var listing = new BlockingList();
        Client tracker = new Client(listing::page, new WorkSource.Fetch.Unavailable(PRIVATE, WorkSource.Fetch.Refusal.GONE, null));
        configureClient(subject, () -> access.watched(sources.get(source).orElseThrow(), () -> tracker));

        try {
            assertUnavailable(subject, "did not confirm access");
            assertEquals(4, count("SELECT scan_spent FROM work_source WHERE id=?", source));
            assertEquals(2, listing.pages.get());
        } finally {
            listing.release.complete(null);
        }
        assertTrue(listing.worker.get(5, TimeUnit.SECONDS).join(java.time.Duration.ofSeconds(5)));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND position=0 AND failures=0", source));
        assertEquals(CURSOR, sources.get(source).orElseThrow().cursor());
        assertEquals(0, count("SELECT count(*) FROM work_scan_seen WHERE source_id=?", source));
    }

    private final class BlockingList {
        final CompletableFuture<Void> release = new CompletableFuture<>();
        final CompletableFuture<Thread> worker = new CompletableFuture<>();
        final java.util.concurrent.atomic.AtomicInteger pages = new java.util.concurrent.atomic.AtomicInteger();

        WorkPage<WorkIssueLocation> page() {
            if (pages.incrementAndGet() == 1) return new WorkPage<>(List.of(issue), "TEST-next");
            worker.complete(Thread.currentThread());
            release.join();
            return new WorkPage<>(List.of(), null);
        }
    }

    @Test void successfulCheckpointIsQuiet() {
        WorkSourceScanner subject = new WorkSourceScanner();
        configure(subject, () -> new WorkPage<>(List.of(), "TEST-next"));
        Scan result = capture(subject);
        assertTrue(result.success());
        assertTrue(result.records().isEmpty());
        WorkSourceRegistry.Source after = sources.get(source).orElseThrow();
        assertEquals("healthy", after.health());
        assertEquals("TEST-next", after.cursor());
    }

    private long pendingCount() throws SQLException {
        return count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source);
    }

    private Scan failed(Supplier<WorkPage<WorkIssueLocation>> page, String reason) throws SQLException {
        WorkSourceScanner subject = new WorkSourceScanner();
        configure(subject, page);
        return assertUnavailable(subject, reason);
    }

    private Scan assertUnavailable(WorkSourceScanner subject, String reason) throws SQLException {
        executeWith("UPDATE work_source SET scan_cursor=? WHERE id=?", CURSOR, source);
        Scan result = capture(subject);
        assertFalse(result.success());
        List<LogRecord> records = result.records();
        WorkSourceRegistry.Source after = sources.get(source).orElseThrow();
        assertEquals("scan_unavailable", after.health());
        assertEquals(CURSOR, after.cursor());
        assertEquals(1, records.size());
        LogRecord warning = records.getFirst();
        assertEquals(Level.WARNING.intValue(), warning.getLevel().intValue());
        String logged = warning.getMessage() + Arrays.deepToString(warning.getParameters());
        assertTrue(logged.contains(source.toString()));
        assertTrue(logged.contains(reason));
        boolean unknown = reason.equals(UNKNOWN);
        assertEquals(unknown, warning.getThrown() != null, "only an unexpected failure carries its stack frames");
        return result;
    }

    private record Scan(boolean success, List<LogRecord> records, boolean interrupted) {
        Throwable thrown() { return records.getFirst().getThrown(); }
    }

    private Scan capture(WorkSourceScanner subject) {
        Logger logger = Logger.getLogger(WorkSourceScanner.class.getName());
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        boolean success;
        boolean interrupted;
        logger.addHandler(handler);
        try {
            success = subject.scan(source);
        } finally {
            interrupted = Thread.interrupted(); // read and clear, so no later database call sees the flag
            logger.removeHandler(handler);
        }
        records.forEach(this::assertSafe);
        return new Scan(success, List.copyOf(records), interrupted);
    }

    private void assertSafe(LogRecord record) {
        Throwable thrown = record.getThrown();
        if (thrown != null) {
            assertInstanceOf(WorkSourceScanner.UnexpectedCandidateFailure.class, thrown);
            assertNull(thrown.getCause());
            assertEquals(0, thrown.getSuppressed().length);
        }
        String full = new SimpleFormatter().format(record) + record.getMessage() + Arrays.deepToString(record.getParameters());
        for (String marker : List.of("TEST-ticket", "example.invalid", "Bearer", "TEST-work-token", SECRET,
                CURSOR, "TEST-next", scope, forge.baseUrl(), "TEST-remote-title-secret", "TEST-remote-body-secret")) {
            assertFalse(full.contains(marker));
        }
    }

    private void configure(WorkSourceScanner subject, Supplier<WorkPage<WorkIssueLocation>> page) {
        configureClient(subject, () -> new Client(page, null));
    }

    private void configureClient(WorkSourceScanner subject, Supplier<WorkSource> clientFactory) {
        subject.dataSource = dataSource;
        subject.policies = policies;
        subject.store = store;
        subject.titles = titles;
        subject.titleRecheck = new WorkTitleRecheck() {
            @Override void afterScan(UUID id) { /* its reads are WorkTitleRecheckTest's subject */ }
            @Override boolean beforeScan(UUID id) { return false; }
        };
        subject.waits = waits;
        subject.idle = idle;
        subject.batch = batch;
        subject.recovery = recovery;
        subject.closure = closure;
        subject.sources = new WorkSourceRegistry() {
            @Override public Optional<Source> get(UUID id) { return sources.get(id); }
            @Override Optional<Source> get(Connection c, UUID id, boolean lock) throws SQLException {
                return sources.get(c, id, lock);
            }
            @Override public void health(UUID id, String health) { sources.health(id, health); }
            @Override public WorkSource client(Source current) { return clientFactory.get(); }
        };
    }

    private record Client(Supplier<WorkPage<WorkIssueLocation>> page, WorkSource.Fetch refusal) implements WorkSource {
        @Override public WorkPage<WorkIssueLocation> candidates(String cursor) { return page.get(); }
        @Override public Fetch fetch(WorkIssueLocation issue) {
            if (refusal != null) return refusal;
            WorkIssueRef ref = issue.ref();
            WorkIssueRef other = new WorkIssueRef(ref.type(), ref.origin(), ref.projectId(), "TEST-other");
            WorkIssueLocation changed = new WorkIssueLocation(other, issue.issueKey(), issue.link());
            return new Fetch.Found(new WorkTicket(changed, "TEST-remote-title-secret", PRIVATE, "open", Set.of()));
        }
        @Override public Set<Capability> capabilities() { throw new AssertionError(); }
        @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue, String cursor) { throw new AssertionError(); }
        @Override public String comment(WorkIssueLocation issue, String text, String effect) { throw new AssertionError(); }
        @Override public void transition(WorkIssueLocation issue, String transition, String effect) { throw new AssertionError(); }
    }
}
