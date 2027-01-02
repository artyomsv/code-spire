package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.orchestrator.work.WorkReviewChecksTest.Body;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewChecks.Evidence;
import dev.codespire.orchestrator.work.WorkReviewChecksTest.Fake;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkReviewStatusEvidenceTest {
    // Even misleading handles must never lead to a job operation.
    private static FailedCheck status(String description) {
        return new FailedCheck("TEST-context", "failure", description, "", List.of(), "TEST-log", "TEST-run").asCommitStatus();
    }

    private static final class Source extends Fake {
        final AtomicInteger definitions = new AtomicInteger();
        final AtomicInteger annotationsRead = new AtomicInteger();

        @Override public List<String> fetchCiDefinitions(RepoRef repo, String sha) {
            definitions.incrementAndGet();
            return super.fetchCiDefinitions(repo, sha);
        }

        @Override public List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String runRef) {
            annotationsRead.incrementAndGet();
            return super.fetchCheckAnnotations(repo, runRef);
        }
    }

    @Test void statusNeverEntersDiscoveryOrRerunSelection() {
        Source source = new Source();
        source.scope = CheckScope.REQUIRED;
        FailedCheck signal = status("TEST-problem");
        source.held = List.of(signal);
        Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(List.of(WorkReviewFixPrompt.status(1, "TEST-problem")), evidence.targets());
        assertEquals(0, source.definitions.get());
        assertNull(evidence.logs());
        source.held = List.of(signal, WorkReviewChecksTest.FAIL);
        assertEquals(List.of(WorkReviewChecksTest.FAIL), WorkReviewChecks.jobs(source.held));
        assertEquals(2, source.read().targets().size());
        assertEquals(Set.of("1"), source.reads);
        assertEquals(0, source.annotationsRead.get());
        assertTrue(source.discoveries.isEmpty());
    }

    @Test void onlyADescribedStatusStartsARepairBesideAnExternalJobFailure() {
        Fake source = new Fake();
        source.logBody = new Body("Connection timeout fetching a plugin");
        source.held = List.of(status(null), WorkReviewChecksTest.FAIL);
        assertEquals(UNLOCATED, source.read().outcome());

        source.held = List.of(status("TEST-migration collision"), WorkReviewChecksTest.FAIL);
        Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(WorkReviewFixPrompt.status(1, "TEST-migration collision"), evidence.targets().getFirst());
        assertEquals(CheckCause.DEPENDENCY_TRANSFER, evidence.targets().getLast().cause());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "\033[31m\t"})
    void noUsableDescriptionProvidesNoEvidence(String description) {
        Source source = new Source();
        source.held = List.of(status(description));
        assertEquals(UNLOCATED, source.read().outcome());
        assertTrue(source.reads.isEmpty());
        assertEquals(0, source.definitions.get());
    }

    @Test void aCountedStatusDoesNotNeedAContextName() {
        Fake source = new Fake();
        source.held = List.of(new FailedCheck("", "failure", "TEST-problem", "", List.of()).asCommitStatus());
        assertEquals(READY, source.read().outcome());
    }

    @Test void jobTitleAloneDoesNotCount() {
        Fake source = new Fake();
        source.held = List.of(new FailedCheck("build", "failure", "TEST-problem", "", List.of()));
        assertEquals(UNLOCATED, source.read().outcome());
    }

    @Test void boundTheScrubbedTargetAndRejectAnOversizedBatchAsAWhole() {
        Fake source = new Fake();
        String prefix = "TEST user@example.invalid ";
        FailedCheck signal = status(prefix + "x".repeat(2_000));
        source.held = List.of(signal);
        String text = source.read().targets().getFirst().message();
        assertEquals(WorkReviewChecks.MAX_STATUS, text.length());
        assertTrue(text.startsWith("TEST [redacted] "));
        source.held = Collections.nCopies(WorkReviewCheckRead.MAX_JOBS, signal);
        Evidence oversized = source.read();
        assertEquals(INSUFFICIENT, oversized.outcome());
        assertTrue(oversized.targets().isEmpty());
    }
}
