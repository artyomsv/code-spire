package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewCheckTimeoutTest.Expiring;
import dev.codespire.orchestrator.work.WorkReviewChecks.Evidence;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.READY;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.annotated;
import static org.junit.jupiter.api.Assertions.*;

class WorkReviewRelatedTimeoutTest {
    @Test void aUsableLogTimeoutCannotMaskStalledRelatedJobDiscovery() {
        assertRetry(new Expiring() {
            @Override public RelatedFailures fetchRelatedFailures(RepoRef repo, String head, FailedCheck check) {
                stall();
                return super.fetchRelatedFailures(repo, head, check);
            }
        });
    }

    @Test void aUsableLogTimeoutCannotMaskStalledRepositoryVerification() {
        assertRetry(new Expiring() {
            @Override public List<String> fetchDiagnosticPaths(RepoRef repo, String head) {
                stall();
                return super.fetchDiagnosticPaths(repo, head);
            }
        });
    }

    private static void stall() {
        try { Thread.sleep(Duration.ofMinutes(1)); }
        catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
    }

    private static void assertRetry(Expiring source) {
        source.scope = CheckScope.REQUIRED;
        source.held = List.of(annotated("build", "1", "11"), annotated("other", "summary", "summary-run"));
        source.related = new RelatedFailures(List.of(new RelatedJob("test-1", "2", "22", true)), true);
        source.logBody = new WorkReviewChecksTest.Body("WorkGateChannelsIT FAILED");
        Evidence evidence = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> source.read(Duration.ofMillis(500)));
        assertEquals(READY, evidence.outcome());
        assertTrue(evidence.targets().getFirst().message().startsWith("EarlyTest FAILED\n"));
        assertEquals(CheckDiagnostics.UNAVAILABLE, evidence.targets().getLast().message());
        assertTrue(evidence.retryable());
    }
}
