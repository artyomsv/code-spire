package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.secrets.SecretScrub;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.FAILED_STEP;
import static org.junit.jupiter.api.Assertions.*;

class CheckLogScanTest {
    private static final String STEP = "##[group]Run test\nshell: bash\n##[endgroup]\n";

    static CheckLogScan.Result scan(String text) {
        return scan(text, Stop.EOF);
    }

    private static CheckLogScan.Result scan(String text, Stop stop) {
        CheckLogScan scan = new CheckLogScan(SecretScrub.none(), CheckScope.REQUIRED);
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) scan.accept(new byte[]{b}, 1);
        return scan.finish(stop);
    }

    @Test void onlyLaterMarkersConfirmOutputEvenAcrossChunkAndCharacterBoundaries() {
        String log = STEP + "SkipTest FAILED\r\n" + STEP + "FirstTest > 🧪 FAILED\r"
                + "##[group]Run tests\rGroupedTest FAILED\r##[endgroup]" + FAILED_STEP
                + STEP + "##[group]LastTest FAILED\n##[endgroup]" + FAILED_STEP
                + STEP + "AfterTest FAILED\n";
        for (Stop stop : List.of(Stop.EOF, Stop.SIZE)) {
            CheckLogScan.Result result = scan(log, stop);
            assertEquals(List.of("FirstTest FAILED", "GroupedTest FAILED", "LastTest FAILED"), result.direct().tests());
            assertFalse(result.candidates().contains("SkipTest"));
            assertFalse(result.candidates().contains("AfterTest"));
        }
    }

    @Test void onlyEofFinishesAnUnterminatedMarkerOrAllowsTheWholeLogFallback() {
        String log = STEP + "EarlyTest FAILED\n" + STEP + "LateTest FAILED";
        assertEquals(List.of("EarlyTest FAILED", "LateTest FAILED"), scan(log).direct().tests());
        assertTrue(scan(log, Stop.SIZE).direct().empty());
        String marked = log + FAILED_STEP.stripTrailing();
        assertEquals(List.of("LateTest FAILED"), scan(marked).direct().tests());
        assertTrue(scan(marked, Stop.SIZE).direct().empty());
    }

    @Test void malformedAndOverlongLinesCannotSupplyEitherEndAsAFact() {
        CheckLogScan scan = new CheckLogScan(SecretScrub.none(), CheckScope.REQUIRED);
        byte[] prefix = "FakeTest FAILED".getBytes(StandardCharsets.UTF_8);
        scan.accept(prefix, prefix.length);
        scan.accept(new byte[]{(byte) 0xc3, 10}, 2);
        byte[] text = ("LongTest FAILED " + "x".repeat(768) + " bad.ts:12 error\rSafeTest FAILED\n")
                .getBytes(StandardCharsets.UTF_8);
        scan.accept(text, text.length);
        assertEquals(List.of("SafeTest FAILED"), scan.finish(Stop.EOF).direct().tests());
    }

    @Test void damagedRunHeadersWithoutRunnerEvidenceKeepTheStepAndGroup() {
        for (byte[] title : List.of("x".repeat(4096).getBytes(StandardCharsets.UTF_8), new byte[]{(byte) 0xc3})) {
            CheckLogScan scan = new CheckLogScan(SecretScrub.none(), CheckScope.ALL);
            byte[] start = "BeforeTest FAILED\n##[group]Run ".getBytes(StandardCharsets.UTF_8);
            byte[] end = ("\nGroupedTest FAILED\n##[endgroup]" + FAILED_STEP).getBytes(StandardCharsets.UTF_8);
            scan.accept(start, start.length);
            scan.accept(title, title.length);
            scan.accept(end, end.length);
            assertEquals(List.of("BeforeTest FAILED", "GroupedTest FAILED"), scan.finish(Stop.EOF).direct().tests());
        }
    }

    @Test void anOverlongRunnerTitleStillExcludesTheCommandAndEnvironment() {
        String log = "BeforeTest FAILED\n##[group]Run " + "x".repeat(4096)
                + "\nEchoTest FAILED\nshell: bash\nenv:\n  KEY: src/fake.ts:3 error\n##[endgroup]\n"
                + "RealTest FAILED" + FAILED_STEP;
        assertEquals(List.of("RealTest FAILED"), scan(log).direct().tests());
    }

    @Test void lateVerificationUsesScrubbedFactsBeforeApplyingTheLimit() {
        SecretScrub scrub = SecretScrub.of(List.of(new SecretScrub.Credential("TEST-user", "TESTHidden")));
        CheckLogScan scan = new CheckLogScan(scrub, CheckScope.REQUIRED);
        String log = IntStream.rangeClosed(1, 16).mapToObj(i -> "Unknown" + i + "Test FAILED\n")
                .collect(java.util.stream.Collectors.joining())
                + "SafeTest > TESTHidden FAILED\nTEST\033[31mHiddenTest FAILED\na.SafeTest FAILED" + FAILED_STEP;
        byte[] bytes = log.getBytes(StandardCharsets.UTF_8);
        scan.accept(bytes, bytes.length);
        CheckLogScan.Result result = scan.finish(Stop.SIZE);
        assertEquals(16, result.direct().tests().size());
        assertFalse(result.direct().tests().contains("SafeTest FAILED"));
        assertFalse(result.candidates().contains("TESTHidden"));
        RelatedCheckFacts paths = RelatedCheckFacts.from(List.of("tests/SafeTest.java", "tests/TESTHiddenTest.java"));
        assertEquals(List.of("SafeTest FAILED"), result.related(paths).tests());
    }

    @Test void repeatedStepsAndToolGroupsKeepTheFirstSixteenAndStillFindLateErrors() {
        List<String> names = IntStream.rangeClosed(1, 17).mapToObj(i -> "Case" + i + "Test FAILED").toList();
        String log = STEP + String.join("\n", names.subList(0, 10)) + FAILED_STEP
                + STEP + "##[group]Run tests\n" + String.join("\n", names) + "\n##[endgroup]\n"
                + "src/a.ts:7 error TS1234" + FAILED_STEP;
        for (Stop stop : List.of(Stop.EOF, Stop.SIZE, Stop.TIME)) {
            var result = scan(log, stop);
            assertEquals(names.subList(0, 16), result.direct().tests());
            assertEquals(List.of("src/a.ts:7 error TS1234"), result.direct().diagnostics());
        }
    }

    @Test void cancellationKeepsVerifiedNamesBeforeRecentNamesAndSourceErrors() {
        RelatedCheckFacts paths = RelatedCheckFacts.from(List.of("EarlyTest.java", "LateTest.java", "src/a.ts"));
        String first = "pkg.EarlyTest FAILED" + FAILED_STEP;
        CheckDiagnostics.Facts verified = new CheckDiagnostics.Facts();
        verified.keep("EarlyTest FAILED");
        String noise = "UnknownTest FAILED\nOtherTest FAILED\n".repeat(300);
        String recent = "LateTest FAILED\nEarlyTest FAILED\nsrc/a.ts:1 error\nsrc/a.ts:2 error\n"
                + "src/a.ts:3 error\nsrc/a.ts:4 error" + FAILED_STEP;
        CheckLogScan.Result result = scan(first + noise + recent, Stop.TIME).withVerified(verified.detach());
        CheckDiagnostics.Log snapshot = result.verifiedSnapshot(paths);
        assertEquals(List.of("EarlyTest FAILED", "LateTest FAILED"), snapshot.tests());
        assertEquals(4, snapshot.diagnostics().size());
        assertEquals(result.related(paths), snapshot);
    }

    @Test void discardedStepsCannotInflateCountsOrReserveDisplaySlots() {
        String earlier = STEP + CheckLogOmissionsTest.failures(25) + "\n";
        String confirmed = STEP + "Case19Test FAILED\n" + CheckLogOmissionsTest.failures(18) + FAILED_STEP;
        CheckDiagnostics.Log log = scan(earlier + confirmed + STEP + "PendingTest FAILED\n", Stop.SIZE).direct();
        assertEquals("Case19Test FAILED", log.tests().getFirst());
        assertEquals(16, log.tests().size());
        assertEquals(3, log.omitted());
    }

    @Test void verifiedOverlapDoesNotCountAnOmittedNameTwice() {
        RelatedCheckFacts paths = RelatedCheckFacts.from(IntStream.rangeClosed(1, 19).mapToObj(i -> "Case" + i + "Test.java").toList());
        CheckDiagnostics.Facts prefix = new CheckDiagnostics.Facts();
        CheckLogOmissionsTest.failures(18).lines().forEach(prefix::keep);
        CheckLogScan.Result result = scan(CheckLogOmissionsTest.NINETEEN, Stop.TIME).withVerified(prefix.detach());
        assertEquals(3, result.verifiedSnapshot(paths).omitted());
        assertEquals(result.related(paths), result.verifiedSnapshot(paths));
    }

    @Test void discardedStepsAndRunnerGroupsReleaseTheirNames() {
        CheckLogScan scan = new CheckLogScan(SecretScrub.none(), CheckScope.ALL);
        byte[] confirmed = ("FirstTest FAILED" + FAILED_STEP).getBytes(StandardCharsets.UTF_8);
        scan.accept(confirmed, confirmed.length);
        for (int i = 0; i < 1000; i++) {
            String text = "Skip" + i + "Test FAILED\n##[group]Run tests\nEcho" + i
                    + "Test FAILED\nshell: bash\n##[endgroup]\n";
            byte[] chunk = text.getBytes(StandardCharsets.UTF_8);
            scan.accept(chunk, chunk.length);
            assertEquals(1, scan.retainedIdentifiers());
        }
        assertEquals(List.of("FirstTest FAILED"), scan.finish(Stop.EOF).direct().tests());
    }

    @Test void confirmedStepsRetainEachDistinctNameOnce() {
        for (int distinct : List.of(2, 4096)) {
            CheckLogScan scan = new CheckLogScan(SecretScrub.none(), CheckScope.ALL);
            for (int i = 0; i < 8192; i++) {
                String text = (i % 128 == 0 ? "##[group]Run tests\n" : "") + "Case" + (i % distinct)
                        + "Test FAILED\n" + (i % 128 == 127 ? "##[endgroup]" + FAILED_STEP : "");
                byte[] chunk = text.getBytes(StandardCharsets.UTF_8);
                scan.accept(chunk, chunk.length);
            }
            CheckLogScan.Result result = scan.finish(Stop.SIZE);
            assertEquals(distinct, scan.retainedIdentifiers());
            assertEquals(Math.min(16, distinct), result.direct().tests().size());
            assertEquals(Math.max(0, distinct - 16), result.direct().omitted());
            assertEquals("", result.candidates());
        }
    }

    @Test void anUnterminatedDumpNeverGrowsTheLineBuffer() {
        byte[] chunk = new byte[CheckLogStream.CHUNK_BYTES];
        Arrays.fill(chunk, (byte) 'x');
        for (int count : List.of(2, 128, 512)) {
            CheckLogScan scan = new CheckLogScan(SecretScrub.none(), CheckScope.REQUIRED);
            byte[] prefix = "FakeTest FAILED ".getBytes(StandardCharsets.UTF_8);
            scan.accept(prefix, prefix.length);
            for (int i = 0; i < count; i++) scan.accept(chunk, chunk.length);
            assertEquals(2304, scan.highWaterBytes());
            CheckLogScan.Result result = scan.finish(Stop.EOF);
            assertEquals("", result.candidates());
            assertTrue(result.direct().empty());
        }
    }
}
