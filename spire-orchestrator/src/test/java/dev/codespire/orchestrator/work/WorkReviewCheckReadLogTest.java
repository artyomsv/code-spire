package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewChecksTest.Fake;
import dev.codespire.orchestrator.work.WorkReviewChecksTest.SharedLog;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.Test;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.LOG_KIB;
import static org.junit.jupiter.api.Assertions.*;

/** A read that ends without an answer says which one it was, once, and quotes nothing. */
class WorkReviewCheckReadLogTest {

    private static List<String> warningsOf(Runnable action) {
        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord line) {
                if (line.getLevel().intValue() < Level.WARNING.intValue()) return;
                String text = line instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : line.getMessage();
                warnings.add(text + (line.getThrown() == null ? "" : " " + line.getThrown()));
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(CheckRead.class.getName());
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
        return warnings.stream().map(line -> line.replaceAll("after \\d+ ms", "after N ms")).sorted().toList();
    }

    private static String ended(String read, Class<?> why) {
        return "failed checks: the read of " + read + " ended without an answer after N ms (" + why.getName() + ")";
    }

    @Test void aRecoveredSharedLogSuppliesBothTargetsAndOneSizeWithoutALogicalWarning() {
        long size = LOG_KIB * 1024L + 1;
        SharedLog source = new SharedLog(new LogTail(
                "src/Cut.ts:9 error TS1000\nsrc/Main.ts:44 error TS2322: TEST", true, size));
        assertEquals(List.of(), warningsOf(() -> assertRecovered(source, size)));
        assertEquals(List.of(LOG_KIB * 1024), source.limits);
    }

    @Test void anExhaustedSharedLogWarnsOnceAndKeepsBothChecksWithoutDiagnostics() {
        SharedLog source = new SharedLog(null);
        assertEquals(List.of(ended("log 1", IllegalStateException.class)),
                warningsOf(() -> assertExhausted(source)));
        assertEquals(List.of(LOG_KIB * 1024), source.limits);
    }

    @Test void anAnnotationStillLocatesAFailureAfterTheSharedLogTimesOut() {
        SharedLog source = new SharedLog(null);
        source.annotations = List.of(new CheckAnnotation("src/a.ts", 7));
        assertEquals(List.of(ended("log 1", IllegalStateException.class)),
                warningsOf(() -> assertLocatedByAnnotation(source)));
        assertEquals(List.of(LOG_KIB * 1024), source.limits);
    }

    private static void assertRecovered(SharedLog source, long size) {
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(new CheckLogNotice(WorkReviewChecksTest.HEAD, LOG_KIB, 1, 1, size), evidence.logs());
        assertEquals(WorkReviewChecks.Outcome.READY, evidence.outcome());
        assertEquals(List.of("src/Main.ts:44 error TS2322", "src/Main.ts:44 error TS2322"),
                evidence.targets().stream().map(WorkReviewFixPrompt.Target::message).toList());
    }

    private static void assertExhausted(SharedLog source) {
        WorkReviewChecks.Evidence evidence = source.read();
        assertNull(evidence.logs());
        assertEquals(WorkReviewChecks.Outcome.INSUFFICIENT, evidence.outcome());
<<<<<<< HEAD
        assertEquals(List.of(
                new WorkReviewFixPrompt.Target(1, "check:1", "BLOCKER", "build",
                        CheckDiagnostics.UNAVAILABLE, null, true, CheckCause.UNKNOWN),
                new WorkReviewFixPrompt.Target(2, "check:2", "BLOCKER", "other",
                        CheckDiagnostics.UNAVAILABLE, null, true, CheckCause.UNKNOWN)),
                evidence.targets());
=======
        // The checks stay named for the person who takes over. Without a location they start no repair.
        assertEquals(List.of("build", "other"), evidence.targets().stream().map(WorkReviewFixPrompt.Target::location).toList());
        assertEquals(List.of(CheckDiagnostics.UNAVAILABLE, CheckDiagnostics.UNAVAILABLE),
                evidence.targets().stream().map(WorkReviewFixPrompt.Target::message).toList());
>>>>>>> spire-base-1d87067a377dbc5bec834000c1915711a92b7a86
    }

    private static void assertLocatedByAnnotation(SharedLog source) {
        WorkReviewChecks.Evidence evidence = source.read();
        assertNull(evidence.logs());
        assertEquals(WorkReviewChecks.Outcome.READY, evidence.outcome());
        assertEquals(List.of(CheckDiagnostics.UNAVAILABLE, "src/a.ts:7 error"),
                evidence.targets().stream().map(WorkReviewFixPrompt.Target::message).toList());
    }

    @Test void aStalledLogIsNamedAndNotTheSearchThatWaitedForIt() {
        Fake source = new Fake() {
            @Override public LogTail fetchCheckLogTail(RepoRef repo, CheckRun job, int bytes) {
                try { Thread.sleep(30_000); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                return null;
            }
        };
        assertEquals(List.of(ended("log 1", java.util.concurrent.TimeoutException.class)),
                warningsOf(() -> source.read(Duration.ofMillis(200))));
    }

    /** With required checks the discovery of related jobs waits for the same log. */
    @Test void aRefusedLogIsNamedOnceWithoutTheMessage() {
        Fake source = new Fake();
        source.scope = CheckScope.REQUIRED;
        source.held = List.of(WorkReviewChecksTest.annotated("build", "denied", null));
        assertEquals(List.of(ended("log denied", IllegalStateException.class)), warningsOf(source::read));
    }

    @Test void refusedAnnotationsAndCiFilesAreNamedToo() {
        Fake source = new Fake();
        source.files = null;
        source.held = List.of(WorkReviewChecksTest.annotated("build", "1", "denied"));
        assertEquals(List.of(ended("CI files " + WorkReviewChecksTest.HEAD, IllegalStateException.class),
                ended("annotations denied", IllegalStateException.class)), warningsOf(source::read));
    }

    @Test void aReadThatAnsweredSaysNothing() {
        assertEquals(List.of(), warningsOf(new Fake()::read));
        Fake source = new Fake();
        source.tail = new LogTail("Could not download plugin TEST-private: connection timed out", true);
        assertEquals(List.of(), warningsOf(source::read));
    }
}
