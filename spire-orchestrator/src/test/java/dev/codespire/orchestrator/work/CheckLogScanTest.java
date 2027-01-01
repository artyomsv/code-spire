package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.secrets.SecretScrub;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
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
            assertEquals(List.of("FirstTest FAILED", "GroupedTest FAILED", "LastTest FAILED"), result.direct().facts());
            assertFalse(result.candidates().contains("SkipTest"));
            assertFalse(result.candidates().contains("AfterTest"));
        }
    }

    @Test void onlyEofFinishesAnUnterminatedMarkerOrAllowsTheWholeLogFallback() {
        String log = STEP + "EarlyTest FAILED\n" + STEP + "LateTest FAILED";
        assertEquals(List.of("EarlyTest FAILED", "LateTest FAILED"), scan(log).direct().facts());
        assertTrue(scan(log, Stop.SIZE).direct().facts().isEmpty());
        String marked = log + FAILED_STEP.stripTrailing();
        assertEquals(List.of("LateTest FAILED"), scan(marked).direct().facts());
        assertTrue(scan(marked, Stop.SIZE).direct().facts().isEmpty());
    }

    @Test void malformedAndOverlongLinesCannotSupplyEitherEndAsAFact() {
        CheckLogScan scan = new CheckLogScan(SecretScrub.none(), CheckScope.REQUIRED);
        byte[] prefix = "FakeTest FAILED".getBytes(StandardCharsets.UTF_8);
        scan.accept(prefix, prefix.length);
        scan.accept(new byte[]{(byte) 0xc3, 10}, 2);
        byte[] text = ("LongTest FAILED " + "x".repeat(768) + " bad.ts:12 error\rSafeTest FAILED\n")
                .getBytes(StandardCharsets.UTF_8);
        scan.accept(text, text.length);
        assertEquals(List.of("SafeTest FAILED"), scan.finish(Stop.EOF).direct().facts());
    }

    @Test void anOverlongRunnerTitleStillExcludesTheCommandAndEnvironment() {
        String log = "BeforeTest FAILED\n##[group]Run " + "x".repeat(4096)
                + "\nEchoTest FAILED\nshell: bash\nenv:\n  KEY: src/fake.ts:3 error\n##[endgroup]\n"
                + "RealTest FAILED" + FAILED_STEP;
        assertEquals(List.of("RealTest FAILED"), scan(log).direct().facts());
    }

    @Test void lateVerificationUsesScrubbedFactsBeforeApplyingTheLimit() {
        SecretScrub scrub = SecretScrub.of(List.of(new SecretScrub.Credential("TEST-user", "TESTHidden")));
        CheckLogScan scan = new CheckLogScan(scrub, CheckScope.REQUIRED);
        String log = "SafeTest > TESTHidden FAILED\nTEST\033[31mHiddenTest FAILED\n"
                + "OneTest FAILED\nTwoTest FAILED\nThreeTest FAILED\nFourTest FAILED" + FAILED_STEP;
        byte[] bytes = log.getBytes(StandardCharsets.UTF_8);
        scan.accept(bytes, bytes.length);
        CheckLogScan.Result result = scan.finish(Stop.SIZE);
        assertEquals(4, result.direct().facts().size());
        assertFalse(result.direct().facts().contains("SafeTest FAILED"));
        assertFalse(result.candidates().contains("TESTHidden"));
        RelatedCheckFacts paths = RelatedCheckFacts.from(List.of("tests/SafeTest.java", "tests/TESTHiddenTest.java"));
        assertEquals(List.of("SafeTest FAILED"), result.related(paths).facts());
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
            assertTrue(result.direct().facts().isEmpty());
        }
    }
}
