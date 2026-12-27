package dev.codespire.worker.adapters;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.worker.adapters.RetryingDiffSourceTest.FailingDiffSource;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RetryingDiscoveryTest {
    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");

    @Test
    void forwardsDiscoveryWithoutTurningIncompleteIntoEmpty() {
        FailedCheck check = new FailedCheck("TEST-build", "failure", "", "", List.of(), "11", "22");
        FailingDiffSource delegate = new FailingDiffSource(0, 503) {
            @Override public RelatedFailures fetchRelatedFailures(RepoRef repo, String head, FailedCheck failed) {
                assertEquals(REPO, repo);
                assertEquals("abc123", head);
                assertEquals(check, failed);
                return RelatedFailures.INCOMPLETE;
            }
        };
        assertEquals(RelatedFailures.INCOMPLETE, new RetryingDiffSource(delegate).fetchRelatedFailures(REPO, "abc123", check));
        assertEquals(RelatedFailures.NONE, new FailingDiffSource(0, 503).fetchRelatedFailures(REPO, "abc123", check));
    }

    @Test void forwardsTheReviewedCommitForPathVerification() {
        FailingDiffSource delegate = new FailingDiffSource(0, 503) {
            @Override public List<String> fetchDiagnosticPaths(RepoRef repo, String commit) {
                assertEquals(REPO, repo);
                assertEquals("abc123", commit);
                return List.of("src/Test.java");
            }
        };
        assertEquals(List.of("src/Test.java"), new RetryingDiffSource(delegate).fetchDiagnosticPaths(REPO, "abc123"));
    }
}
