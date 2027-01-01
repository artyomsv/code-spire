package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.orchestrator.work.WorkReviewChecksTest.Body;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.StepSummary;
import java.util.List;
import org.junit.jupiter.api.Test;
import static dev.codespire.orchestrator.work.CheckCause.*;
import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.*;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkReviewCheckCauseTest {
    private static final String DOWNLOAD = "Could not download Gradle plugin TEST-private: connection timed out";
    private static final String RUNNER = "##[error]The runner has lost communication with the server.";
    private static final String LIMIT = "The job exceeded the maximum execution time limit of 60 minutes.";

    private static CheckCause cause(String text) {
        Fake source = new Fake();
        source.logBody = new Body(text);
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(UNLOCATED, evidence.outcome());
        assertFalse(new WorkReviewCheckRepair("review", evidence, false, null, WorkReviewCheckRepair.Cause.CHECKS_FAILED)
                .startsAt(WorkReviewCheckRepair.Place.FREE));
        assertFalse(evidence.toString().contains("TEST-private"));
        return evidence.targets().getFirst().cause();
    }

    @Test void directExternalEvidenceExplainsButCannotStartARepair() {
        assertEquals(DEPENDENCY_TRANSFER, cause(DOWNLOAD));
        assertEquals(DEPENDENCY_TRANSFER, cause("Connection timeout fetching a plugin"));
        assertEquals(DEPENDENCY_TRANSFER, cause("Failed to transfer artifact TEST-private\r\nConnection reset"));
        assertEquals(DEPENDENCY_TRANSFER, cause("> Could not GET 'https://TEST-private.example/plugin.pom'.\n> Connect timed out"));
        assertEquals(RUNNER_LOST, cause(RUNNER));
        assertEquals(TIME_LIMIT, cause(LIMIT));
        Fake source = new Fake();
        source.held = List.of(new FailedCheck("build", "timed_out", "", "", List.of(), "1", null));
        source.logBody = new Body("exit code 1");
        assertEquals(TIME_LIMIT, source.read().targets().getFirst().cause());
        source.logBody = null;
        assertEquals(UNKNOWN, source.read().targets().getFirst().cause());
    }

    @Test void lookalikesConflictsAndCommandEchoesCannotExcuseACheck() {
        for (String text : List.of("Plugin version 1.2 was not found", "Could not download plugin: missing version",
                "Connection timed out", "Process completed with exit code 1", "Test timed out after 2 minutes",
                "runner started", "Downloading plugin\nConnection timed out", "Could not GET 'https://example.invalid/api': connection reset",
                RUNNER + "\n" + DOWNLOAD, DOWNLOAD + "\nAssertionError: TEST-private",
                "##[group]Run echo\nshell: bash\n" + RUNNER + "\n##[endgroup]\nexit 1")) {
            assertEquals(UNKNOWN, cause(text), text);
        }
    }

    @Test void aLaterTaskFailureDisqualifiesAnEarlierTransferTimeout() {
        assertEquals(UNKNOWN, cause(DOWNLOAD + "\nRetry succeeded\n> Task :lint FAILED"));
        assertEquals(UNKNOWN, cause(DOWNLOAD + "\nExecution failed for task ':check'."));
        assertEquals(DEPENDENCY_TRANSFER, cause("Execution failed for task ':check'.\n" + DOWNLOAD));
    }

    @Test void codeAndAnnotationsOverrideAnExternalSignal() {
        Fake source = new Fake();
        source.held = List.of(annotated("build", "1", "2"));
        source.logBody = new Body("ServiceTest > example FAILED\n" + RUNNER);
        assertEquals(CODE, source.read().targets().getFirst().cause());
        source.logBody = new Body(DOWNLOAD);
        source.annotations = List.of(new CheckAnnotation("Service.java", 4));
        WorkReviewChecks.Evidence result = source.read();
        assertEquals(READY, result.outcome());
        assertEquals(CODE, result.targets().getFirst().cause());
        assertEquals("Service.java:4 error", result.targets().getFirst().message());
    }

    @Test void incompleteAndAmbiguousReadsStayUnknown() {
        Fake source = new Fake();
        source.held = List.of(annotated(RUNNER, "1", "denied"));
        source.logBody = new Body(DOWNLOAD);
        assertEquals(UNKNOWN, source.read().targets().getFirst().cause());
        source.held = List.of(annotated(RUNNER, "1", "11"), annotated("build", "1", "12"));
        assertTrue(source.read().targets().stream().allMatch(target -> target.cause() == UNKNOWN));
        source.held = List.of(annotated(RUNNER, "1", "11"));
        for (Body logBody : List.of(new Body("exit 1"), Body.cut(DOWNLOAD + FAILED_STEP),
                new Body("cut\n" + DOWNLOAD, 811_008L))) {
            source.logBody = logBody;
            WorkReviewFixPrompt.Target target = source.read().targets().getFirst();
            assertEquals(UNKNOWN, target.cause());
            assertEquals("Check 1", target.checkName());
        }
    }

    @Test void requiredDiscoveryDoesNotTransferASiblingsCause() {
        WorkReviewRelatedTest.Required source = new WorkReviewRelatedTest.Required();
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", false)), true);
        source.logBody = new Body(DOWNLOAD);
        assertEquals(UNKNOWN, source.read().targets().getFirst().cause());
        source.logBody = new Body("Example.java:7 error");
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(UNKNOWN, evidence.targets().getFirst().cause());
    }

    private static Fake mixed() {
        Fake source = new Fake() {
            @Override public Body body(RepoRef repo, CheckRun job, int bytes) {
                return new Body(switch (job.logRef()) {
                    case "1" -> "exit code 1";
                    case "2" -> DOWNLOAD;
                    default -> "ServiceTest > request FAILED";
                });
            }
        };
        source.held = List.of(annotated("test-1", "3", "33"), annotated("build", "1", "11"), annotated("other", "2", "22"));
        source.related = new RelatedFailures(List.of(new RelatedJob("test-1", "3", "33", true),
                new RelatedJob("other", "2", "22", true)), true);
        return source;
    }

    @Test void completeProofKeepsOnlyNumberedDirectTargetsAndOnlyTheTimeoutMayRemain() {
        Fake source = mixed();
        WorkReviewChecks.Evidence result = source.read();
        assertEquals(READY, result.outcome());
        List<WorkReviewFixPrompt.Target> targets = result.targets();
        assertEquals(List.of(DEPENDENCY_TRANSFER, CODE), targets.stream().map(WorkReviewFixPrompt.Target::cause).toList());
        assertEquals(List.of("check:1", "check:2"), targets.stream().map(WorkReviewFixPrompt.Target::key).toList());
        assertEquals("other", targets.getFirst().checkName());
        String prompt = WorkReviewFixPrompt.checks(targets);
        assertTrue(prompt.contains("T1 [blocking external check]"));
        assertTrue(prompt.contains("T2 [blocking check]"));
        assertTrue(prompt.contains("Report each outstanding external check"));
        assertFalse(prompt.contains("TEST-private"));
        StepSummary left = new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST-private"));
        WorkReviewFixRows.Stored batch = new WorkReviewFixRows.Stored(HEAD, targets, "checks", null);
        assertNull(WorkReviewFixReport.of(batch, HEAD, new WorkReviewFixReport.Told(left, true, true, "changed")).reason());
        source.related = new RelatedFailures(source.related.jobs(), false);
        List<WorkReviewFixPrompt.Target> unproven = source.read().targets();
        assertEquals(3, unproven.size());
        assertEquals(UNKNOWN, unproven.getFirst().cause());
        assertTrue(unproven.getFirst().blocking());
    }

    @Test void adjacencyEndsAtBlankLinesGroupsAndStepBoundaries() {
        String transfer = "Failed to transfer artifact";
        for (String separator : List.of("\n\n", "\n##[group]tests\n", FAILED_STEP))
            assertEquals(UNKNOWN, cause(transfer + separator + "Connection reset" + FAILED_STEP));
        assertEquals(UNKNOWN, cause(DOWNLOAD + "\n##[group]Run tests\n> Task :lint FAILED\n##[endgroup]"));
        assertEquals(RUNNER_LOST, cause(DOWNLOAD + "\n##[group]Run build\nshell: bash\n##[endgroup]\n"
                + RUNNER + FAILED_STEP));
    }
}
