package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.settings.CheckLogLimit;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.logging.Logger;
import org.jboss.logmanager.formatters.PatternFormatter;
import java.util.logging.StreamHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** The saved CI log limit is the one a repair reads with: an error beyond it is not seen, and a larger limit finds it. */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewCheckLogLimitIT extends WorkReviewChecksFixture {
    @Inject WorkReviewChecks checks;
    @Inject CheckLogLimit limit;

    @AfterEach void clearLimit() {
        limit.set(null);
    }

    @Test void theSavedLimitDecidesWhatARepairSees() throws Exception {
        WorkItemEvent item = store.load(delivered(61));
        String log = "src/Main.ts:7 error TS9999: TEST" + WorkReviewChecksTest.FAILED_STEP
                + "TEST noise line\n".repeat(1_280) + "LateTest FAILED" + WorkReviewChecksTest.FAILED_STEP;
        assertTrue(log.length() > 16 * 1024 && log.length() < 32 * 1024);
        gateReads(HEAD);
        measuredLog(11, log);
        List<FailedCheck> red = List.of(new FailedCheck("TEST-types", "failure", "", "", List.of(), "11"));

        limit.set(16);
        WorkReviewChecks.Evidence small = checks.read(item, red, CheckScope.ALL);
        assertEquals(new CheckLogNotice(HEAD, 16, 1, 1, (long) log.length()), small.logs());
        assertEquals(WorkReviewChecks.Outcome.READY, small.outcome());
        String prompt = WorkReviewFixPrompt.checks(small.targets());
        assertTrue(prompt.contains("src/Main.ts:7 error TS9999\nLog was not read to the end because of the size limit (16 KiB)."));
        assertFalse(prompt.contains("LateTest"));

        limit.set(32);
        WorkReviewChecks.Evidence large = checks.read(item, red, CheckScope.ALL);
        assertEquals(new CheckLogNotice(HEAD, 32, 1, 0, null), large.logs());
        assertEquals(16, small.logs().limitKib());
        assertEquals("LateTest FAILED\nsrc/Main.ts:7 error TS9999", large.targets().getFirst().message());
    }

    private static final int KIB = 1024;
    private static final List<FailedCheck> JAVA_JOB = List.of(
            new FailedCheck("TEST-java", "failure", "", "", List.of(), "11"));

    private static final String SECRET = "ghp_" + "T".repeat(36);
    private static final String EARLY = "BacklogEndpointTest FAILED";
    private static final String BOTH = EARLY + "\nNearEofTest FAILED";

    @Test void aSavedFourMibCapCutsOffOnlyTheLateFailureUntilCleared() throws Exception {
        String id = delivered(61);
        failedLongJob(id);
        ByteArrayOutputStream logs = new ByteArrayOutputStream();
        Logger application = Logger.getLogger("dev.codespire");
        StreamHandler capture = new StreamHandler(logs, new PatternFormatter("%s%e%n"));
        application.addHandler(capture);
        try {
            compareLimits(store.load(id));
            clearAndDispatch(id);
        } finally {
            application.removeHandler(capture);
            capture.close();
        }
        assertSafe(logs.toString(StandardCharsets.UTF_8));
    }

    private void failedLongJob(String id) throws Exception {
        String early = step("first") + "BacklogEndpointTest > TEST-display-value FAILED " + SECRET
                + "\nTEST-private-prose" + WorkReviewChecksTest.FAILED_STEP;
        String late = step("last") + "NearEofTest > TEST-late-display FAILED" + WorkReviewChecksTest.FAILED_STEP;
        // Long progress lines keep the fixture independent of per-line regex speed on a busy runner.
        String log = early + (".".repeat(4095) + "\n").repeat(2048) + late;
        failedChecks(id);
        measuredLog(12, log);
        requires("TEST-unit");
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/check-runs/12/annotations")).willReturn(okJson("""
                [{"annotation_level":"failure","path":"src/Service.java","start_line":8,"message":"TEST-hidden-annotation"}]
                """)));
    }

    private void measuredLog(int job, String log) {
        byte[] bytes = log.getBytes(StandardCharsets.UTF_8);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/" + job + "/logs"))
                .willReturn(aResponse().withHeader("Content-Length", Integer.toString(bytes.length)).withBody(bytes)));
    }

    private void compareLimits(WorkItemEvent item) {
        List<FailedCheck> jobs = List.of(new FailedCheck("TEST-unit", "failure", "", "", List.of(), "12", "12"));
        WorkReviewChecks.Evidence initial = checks.read(item, jobs, CheckScope.ALL);
        assertEquals(new CheckLogNotice(HEAD, 16384, 1, 0, null), initial.logs());
        assertComplete(WorkReviewFixPrompt.checks(initial.targets()));
        assertSafe(initial.targets().toString());

        limit.set(4096);
        WorkReviewChecks.Evidence limited = checks.read(item, jobs, CheckScope.ALL);
        assertEquals(4096, limited.logs().limitKib());
        assertEquals(1, limited.logs().oversized());
        String partial = WorkReviewFixPrompt.checks(limited.targets());
        assertTrue(partial.contains(EARLY));
        assertTrue(partial.contains("Log was not read to the end because of the size limit (4096 KiB)."));
        assertFalse(partial.contains("NearEofTest"));
        assertSafe(partial);
        assertSafe(limited.targets().toString());
    }

    private void clearAndDispatch(String id) throws Exception {
        limit.set(null);
        observer.advance(id);
        assertComplete(dispatchedFix().execution().prompt());
        WorkReviewFixRows.Batch batch = reviewFixes.list(id, store.load(id).generation()).getFirst();
        assertComplete(batch.targets().getFirst().message());
        assertSafe(batch.targets().toString());
        assertNull(batch.note());
        assertSafe(store.history(id).toString());
        assertSafe(events.load(review).toString());
        assertSafe(fixResource.get(id).toString());
    }

    private static void assertComplete(String text) {
        assertTrue(text.contains(BOTH + "\nsrc/Service.java:8 error"));
        assertFalse(text.contains("Log was not read to the end"));
        assertSafe(text);
    }

    private static void assertSafe(String text) {
        for (String marker : List.of(SECRET, "TEST-private-prose", "TEST-display-value",
                "TEST-late-display", "TEST-hidden-annotation")) assertFalse(text.contains(marker));
    }

    @Test void clearingTheOldLimitRecoversTheOnlyFailureIn792Kib() throws Exception {
        WorkItemEvent item = store.load(delivered(62));
        stubLog(792, 420, "WorkGateChannelsIT > example FAILED\n");

        limit.set(256);
        WorkReviewChecks.Evidence small = checks.read(item, JAVA_JOB, CheckScope.ALL);
        assertEquals(new CheckLogNotice(HEAD, 256, 1, 1, 792L * KIB), small.logs());
        assertEquals(WorkReviewChecks.Outcome.UNLOCATED, small.outcome());

        limit.set(null);
        assertDefaultRead(item, "WorkGateChannelsIT FAILED");
    }

    @Test void anUnsetLimitFindsBothFailuresOverOneMibFromTheEndOf3261Kib() throws Exception {
        WorkItemEvent item = store.load(delivered(63));
        stubLog(3261, 1536, "WorkGateChannelsIT > example FAILED\nWorkReviewIT > another FAILED\n");
        assertDefaultRead(item, "WorkGateChannelsIT FAILED\nWorkReviewIT FAILED");
    }

    private void assertDefaultRead(WorkItemEvent item, String facts) {
        WorkReviewChecks.Evidence evidence = checks.read(item, JAVA_JOB, CheckScope.ALL);
        assertEquals(new CheckLogNotice(HEAD, 16384, 1, 0, null), evidence.logs());
        assertEquals(WorkReviewChecks.Outcome.READY, evidence.outcome());
        assertEquals(facts, evidence.targets().getFirst().message());
    }

    private void stubLog(int totalKib, int distanceKib, String failures) {
        String before = step("prepare") + "SetupTest > misleading FAILED\n" + step("./gradlew test");
        String after = "##[error]Process completed with exit code 1.\n"
                + step("cleanup") + "CleanupTest > misleading FAILED\n";
        String log = before + padding((totalKib - distanceKib) * KIB - before.length())
                + failures + padding(distanceKib * KIB - failures.length() - after.length()) + after;
        byte[] bytes = log.getBytes(StandardCharsets.UTF_8);
        assertEquals(totalKib * KIB, bytes.length);
        assertEquals(distanceKib * KIB, bytes.length - log.indexOf(failures));
        gateReads(HEAD);
        measuredLog(11, log);
    }

    private static String step(String command) {
        return "##[group]Run " + command + "\nshell: /usr/bin/bash -e {0}\n##[endgroup]\n";
    }

    private static String padding(int bytes) {
        String line = "TEST progress   ".repeat(8) + "\n";
        return line.repeat((bytes - 1) / line.length()) + " ".repeat((bytes - 1) % line.length()) + "\n";
    }
}
