package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.settings.CheckLogLimit;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/11/logs")).willReturn(ok(log)));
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
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/11/logs"))
                .willReturn(aResponse().withBody(bytes)));
    }

    private static String step(String command) {
        return "##[group]Run " + command + "\nshell: /usr/bin/bash -e {0}\n##[endgroup]\n";
    }

    private static String padding(int bytes) {
        String line = "TEST progress   ".repeat(8) + "\n";
        return line.repeat((bytes - 1) / line.length()) + " ".repeat((bytes - 1) % line.length()) + "\n";
    }
}
