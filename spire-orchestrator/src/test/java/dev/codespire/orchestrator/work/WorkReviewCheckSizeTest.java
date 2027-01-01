package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewRelatedTest.Required;
import org.junit.jupiter.api.Test;
import java.util.List;
import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.*;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkReviewCheckSizeTest {
    @Test void anAnnotationCannotCoverTheSummaryWithoutADependencyLog() {
        for (String ref : List.of("missing", "denied")) {
            Required source = new Required();
            source.logBody = null;
            source.annotations = List.of(new CheckAnnotation("Example.java", 7));
            source.related = new RelatedFailures(List.of(new RelatedJob("test-1", ref, "11", true)), true);
            source.scope = CheckScope.ALL;
            source.held = List.of(source.held.getFirst(), annotated("test-1", ref, "11"));
            var evidence = source.read();
            assertEquals(READY, evidence.outcome());
            assertEquals(2, evidence.targets().size());
            assertTrue(evidence.targets().getFirst().blocking());
            assertEquals(CheckDiagnostics.UNAVAILABLE, evidence.targets().getFirst().message());
            assertEquals("Example.java:7 error", evidence.targets().getLast().message());
        }
    }

    @Test void aTruncatedDependencyCannotCoverTheSummary() {
        Required source = new Required();
        source.logBody = Body.cut("EarlyTest FAILED" + FAILED_STEP);
        source.related = new RelatedFailures(List.of(new RelatedJob("test-1", "1", "11", true)), true);
        source.scope = CheckScope.ALL;
        source.held = List.of(source.held.getFirst(), annotated("test-1", "1", "11"));
        var evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(2, evidence.targets().size());
        assertTrue(evidence.targets().getFirst().blocking());
        assertEquals("EarlyTest FAILED\n" + WARNING, evidence.targets().getLast().message());
    }

    @Test void aCutKeepsOnlyConfirmedStepsAndNeverFinishesAPartialLine() {
        Fake source = new Fake();
        source.logBody = Body.cut("EarlyTest FAILED" + FAILED_STEP + "PartialTest FAILED");
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertTrue(prompt.contains("EarlyTest FAILED\n" + WARNING));
        assertFalse(prompt.contains("PartialTest"));
        source.logBody = Body.cut("Main.java:42: error: TEST\n");
        assertEquals(UNLOCATED, source.read().outcome());
        source.logBody = new Body(" ".repeat(LOG_KIB * 1024 - 17) + "\nExactTest FAILED");
        assertEquals(LOG_KIB * 1024L, source.logBody.total());
        assertEquals("ExactTest FAILED", source.read().targets().getFirst().message());
    }

    @Test void failedAnnotationsDoNotPreventClearingAnEarlierWarning() {
        Fake source = new Fake();
        source.held = List.of(annotated("build", "1", "denied"));
        source.logBody = Body.cut("incomplete");
        assertEquals(1, source.read().logs().oversized());
        source.logBody = new Body("exit 1");
        assertEquals(new CheckLogNotice(HEAD, LOG_KIB, 1, 0, null), source.read().logs());
    }

    @Test void aRelatedSizeWarningSurvivesBesideAnotherBlockerButCannotLocateTheRepair() {
        Required source = new Required() {
            @Override public Body body(RepoRef repo, CheckRun job, int bytes) {
                if (job.logRef().equals("1")) return new Body("LocatedTest FAILED");
                return super.body(repo, job, bytes);
            }
        };
        source.related = new RelatedFailures(List.of(new RelatedJob("test-1", "2", "22", true)), true);
        source.logBody = Body.cut("WorkGateChannelsIT FAILED\n");
        assertEquals(UNLOCATED, source.read().outcome());
        source.held = List.of(source.held.getFirst(), annotated("other", "1", "11"));
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(2, evidence.targets().size());
        assertFalse(WorkReviewFixPrompt.hasEvidence(evidence.targets().getFirst()));
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertTrue(prompt.contains("Failed dependency: test-1\n" + CheckDiagnostics.UNAVAILABLE + "\n" + WARNING));
        assertTrue(prompt.contains("LocatedTest FAILED"));
        assertFalse(prompt.contains("WorkGateChannelsIT"));
    }

    @Test void anIncompleteSummaryStaysBlockingEvenWithAProvenDependency() {
        Required source = new Required() {
            @Override public Body body(RepoRef repo, CheckRun job, int bytes) {
                if (job.logRef().equals("summary")) return Body.cut("The job exceeded its time limit" + FAILED_STEP);
                return new Body("LocatedTest FAILED");
            }
        };
        source.scope = CheckScope.ALL;
        source.held = List.of(source.held.getFirst(), annotated("other", "1", "11"));
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "1", "11", true)), true);
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(2, evidence.targets().size());
        WorkReviewFixPrompt.Target first = evidence.targets().getFirst();
        assertTrue(first.blocking());
        assertEquals(CheckCause.UNKNOWN, first.cause());
        assertEquals(CheckDiagnostics.UNAVAILABLE + "\n" + WARNING, first.message());
        assertFalse(evidence.targets().getLast().message().contains(WARNING));
        assertTrue(source.discoveries.isEmpty());
    }
}
