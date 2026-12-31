package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.orchestrator.settings.CheckLogLimit;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

/** An item whose first check repair left a check, because its log said nothing in the part that was read. */
abstract class WorkReviewRecheckFixture extends WorkCheckRerunFixture {
    @Inject CheckLogLimit limit;

    @AfterEach void clearLimit() {
        limit.set(null);
    }

    private void mixedChecks(String id) throws Exception {
        limit.set(16);
        // Keep the failure outside the first tail and inside the second. Long padding lines
        // avoid spending the check reader's time budget parsing thousands of unrelated lines.
        String padding = (".".repeat(1023) + "\n").repeat(20);
        failedChecks(id, "WorkGateChannelsIT > example FAILED\n" + padding);
        requires("TEST-types", "TEST-unit");
    }

    private RunCommand.ExecuteWorkRun mixedDispatch(String id) {
        observer.advance(id);
        RunCommand.ExecuteWorkRun first = dispatchedFix();
        assertTrue(first.execution().prompt().contains("src/Main.ts:7"));
        assertTrue(first.execution().prompt().contains("T2 [blocking check]"));
        assertFalse(first.execution().prompt().contains("WorkGateChannelsIT"));
        return first;
    }

    RunResult.RunFailed noCheckpoint(String id) throws Exception {
        return noCheckpoint(id, Map.of("INPUT", 7L));
    }

    RunResult.RunFailed noCheckpoint(String id, Map<String, Long> usage) throws Exception {
        mixedChecks(id);
        return failWithoutCheckpoint(id, usage);
    }

    void noCheckpointAfterRerun(String id) throws Exception {
        mixedChecks(id);
        eligiblePair();
        observer.advance(id);
        runsAgain(id);
        sent(1);
        theForgeHadTimeToAnswer(id);
        failWithoutCheckpoint(id, Map.of("INPUT", 7L));
    }

    private RunResult.RunFailed failWithoutCheckpoint(String id, Map<String, Long> usage) {
        RunCommand.ExecuteWorkRun first = mixedDispatch(id);
        RunResult.RunFailed failed = new RunResult.RunFailed(first.runId(), "PUBLISHER_FAILED",
                "The held build produced no observed checkpoint", true, usage, List.of())
                .withPayer(first.execution().payer())
                .withFacts(RunFailureFacts.NONE.withPushed(false))
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T2: TEST no location")));
        saga.on(failed);
        handedAtReview(id, "review_fix_checks_left", HEAD);
        limit.set(32);
        return failed;
    }

    RunResult.RunWorkReady mixed(String id) throws Exception {
        mixedChecks(id);
        RunCommand.ExecuteWorkRun first = mixedDispatch(id);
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

    ValidatableResponse resumeReview(String id) {
        return resumeReview(id, store.history(id).size());
    }

    ValidatableResponse resumeReview(String id, int revision) {
        return given().contentType("application/json")
                .body(Map.of("expectedRevision", revision, "readmit", false))
                .post("/api/work-items/" + id + "/resume").then();
    }
}
