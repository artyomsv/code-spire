package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.orchestrator.settings.CheckLogLimit;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** An item whose first check repair left a check, because its log said nothing in the part that was read. */
abstract class WorkReviewRecheckFixture extends WorkReviewChecksFixture {
    @Inject CheckLogLimit limit;

    @AfterEach void clearLimit() {
        limit.set(null);
    }

    RunResult.RunWorkReady mixed(String id) throws Exception {
        limit.set(16);
        failedChecks(id);
        requires("TEST-types", "TEST-unit");
        String log = "WorkGateChannelsIT > example FAILED\n" + "TEST noise line\n".repeat(1280);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/12/logs")).willReturn(ok(log)));
        observer.advance(id);
        RunCommand.ExecuteWorkRun first = dispatchedFix();
        assertTrue(first.execution().prompt().contains("src/Main.ts:7"));
        assertTrue(first.execution().prompt().contains("T2 [blocking check]"));
        assertFalse(first.execution().prompt().contains("WorkGateChannelsIT"));
        RunResult.RunWorkReady ready = new RunResult.RunWorkReady(first.runId(), first.work(), FIXED,
                List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T2: TEST no location")));
        saga.on(ready);
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(1, publications.size());
        assertEquals(1, verifies.size());
        limit.set(32);
        return ready;
    }

    /** The prompt is the message: it tells a log that was not read from one that names nothing. */
    static void assertNamesTheTest(RunCommand.ExecuteWorkRun fix) {
        String prompt = fix.execution().prompt();
        assertTrue(prompt.contains("WorkGateChannelsIT FAILED"), prompt);
    }
}
