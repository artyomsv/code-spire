package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A decline closes its own finding and nothing else (live on artyomsv/spire-test#122): a re-review kept two MAJOR and
 * one MINOR UNCHANGED and declined one MINOR, and the decline's write dropped the three open entries, so the review
 * approved with them still open.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ReviewProjectionDeclineIT {

    private static final RepoRef REPO = new RepoRef("ws", "decline-it");

    @Inject ReviewProjection projection;

    @Test
    void aDeclineKeepsTheOtherCarriedFindingsOpen() {
        String reviewId = "review::ws/decline-it#1";
        Decline decline = new Decline(Decline.Source.RECONCILE, "TEST-dev-id", "TEST-dev");
        reReviewWithOneDecline(reviewId, decline);

        projection.recordDeclined(reviewId, declinedTd(decline));

        assertEquals(3, projection.openBlocking(reviewId, dev.codespire.orchestrator.repository.BlockingRule.at(BlockApprovalAt.MINOR)), "two MAJOR and one MINOR stay open");
        assertEquals(2, projection.openBlocking(reviewId, dev.codespire.orchestrator.repository.BlockingRule.at(BlockApprovalAt.MAJOR)), "the two MAJOR stay open");
        PriorRun prior = projection.priorRunFor(reviewId).orElseThrow();
        assertEquals(3, prior.findings().size(), "the three UNCHANGED findings are carried");
        assertEquals(1, prior.decided().size(), "only the declined finding is decided");
    }

    @Test
    void recordingTheSameDeclineTwiceChangesNothing() {
        String reviewId = "review::ws/decline-it#2";
        Decline decline = new Decline(Decline.Source.RECONCILE, "TEST-dev-id", "TEST-dev");
        reReviewWithOneDecline(reviewId, decline);

        projection.recordDeclined(reviewId, declinedTd(decline));
        projection.recordDeclined(reviewId, declinedTd(decline));

        assertEquals(3, projection.openBlocking(reviewId, dev.codespire.orchestrator.repository.BlockingRule.at(BlockApprovalAt.MINOR)));
        assertEquals(4, projection.loadDetail("ws", "decline-it", 2L).orElseThrow().reconciliation().size(),
                "one entry per finding, the declined one once");
        assertEquals(1, projection.priorRunFor(reviewId).orElseThrow().decided().size());
    }

    /** The saga's order up to the decline: outcome, reconciliation, carried findings, post. No new finding. */
    private void reReviewWithOneDecline(String reviewId, Decline decline) {
        long pr = Long.parseLong(reviewId.substring(reviewId.indexOf('#') + 1));
        projection.registerHeader(reviewId, REPO, pr, "TEST", "a", "aid", "src", "dst", "TEST-c" + pr,
                "http://x", "github", "reviewing", 0);
        List<PriorFinding> prior = List.of(
                new PriorFinding("src/A.java", 1, Severity.MAJOR, "TEST a", "t-a"),
                new PriorFinding("src/B.java", 2, Severity.MAJOR, "TEST b", "t-b"),
                new PriorFinding("src/C.java", 3, Severity.MINOR, "TEST c", "t-c"),
                new PriorFinding("src/D.java", 4, Severity.MINOR, "TEST d", "t-d"));
        List<FindingVerdict> verdicts = List.of(
                new FindingVerdict("t-a", "src/A.java", 1, FindingVerdict.Status.UNCHANGED, "TEST"),
                new FindingVerdict("t-b", "src/B.java", 2, FindingVerdict.Status.UNCHANGED, "TEST"),
                new FindingVerdict("t-c", "src/C.java", 3, FindingVerdict.Status.UNCHANGED, "TEST"),
                new FindingVerdict("t-d", "src/D.java", 4, FindingVerdict.Status.ACKNOWLEDGED, "TEST by design")
                        .withDecline(decline));
        ReviewResult empty = new ReviewResult(List.of(), "summary", ModelUsage.of("m", 1, 1));
        projection.recordOutcome(reviewId, empty, 0);
        projection.recordReconciliation(reviewId, verdicts, prior);
        projection.recordOpenFindings(reviewId, empty, verdicts, prior);
        projection.recordPosted(reviewId, "TEST-c" + pr, "sum", null);
    }

    private static ReviewProjection.Declined declinedTd(Decline decline) {
        return new ReviewProjection.Declined("t-d", "src/D.java:4", Severity.MINOR, "TEST by design", decline);
    }
}
