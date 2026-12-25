package dev.codespire.orchestrator.work;

import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.readmodel.DeferredFindings;
import dev.codespire.orchestrator.readmodel.PullRequestFindings;
import dev.codespire.orchestrator.readmodel.PullRequestFindings.Line;
import dev.codespire.orchestrator.readmodel.PullRequestFindings.State;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the work item page says when a review's record is partial, damaged or not there (artyomsv/code-spire#624). */
@QuarkusTest
@TestSecurity(user = "TEST-review-viewer", roles = "spire-viewer")
class WorkItemReviewEvidenceIT extends WorkItemReviewFixture {

    /** A list whose one entry is right but for the type of its thread, which makes the reader drop the whole list. */
    private static final String THREAD_IS_AN_OBJECT = "'[{\"sev\":\"critical\",\"loc\":\"TEST-file:9\",\"msg\":\"TEST blocker\","
            + "\"status\":\"STILL_OPEN\",\"threadRef\":{\"id\":\"9002\"}}]'";

    private static List<String> messages(PullRequestFindings.Summary shown) {
        return shown.findings().stream().map(Line::message).toList();
    }

    /** One closed entry without a thread used to drop the whole reconciliation, and with it a blocker that is still open. */
    @Test
    void aClosedFindingWithoutAThreadHidesNoOpenBlocker() throws Exception {
        String id = reviewedOnce();
        reviewedAt(id, FIXED);
        reviews.recordReconciliation(review, List.of(
                new FindingVerdict(null, "TEST-file", 5, FindingVerdict.Status.RESOLVED, "TEST fixed"),
                new FindingVerdict("9002", "TEST-file", 9, FindingVerdict.Status.STILL_OPEN, "TEST open")), List.of(
                new PriorFinding("TEST-file", 5, Severity.MINOR, "TEST without a thread", null),
                new PriorFinding("TEST-file", 9, Severity.BLOCKER, "TEST blocker", "9002")));

        PullRequestFindings.Summary shown = summary(id);

        assertEquals(List.of(
                new Line(State.STILL_OPEN, "critical", "TEST-file:9", "TEST blocker", true, PULL + "#discussion_r9002", null),
                new Line(State.FIXED, "suggestion", "TEST-file:5", "TEST without a thread", false, null, null)),
                shown.findings());
        assertEquals(1, shown.blocking());
        assertEquals(1, reviews.openBlocking(review, BlockingRule.at(BlockApprovalAt.BLOCKER)),
                "the verdict and the land gate count it too");
    }

    @Test
    void aSupersededFindingIsClosedAndDoesNotBlock() throws Exception {
        String id = reviewedOnce();
        reviewedAt(id, FIXED);
        reviews.recordReconciliation(review,
                List.of(new FindingVerdict("9002", "TEST-file", 9, FindingVerdict.Status.SUPERSEDED, "TEST replaced")),
                List.of(new PriorFinding("TEST-file", 9, Severity.BLOCKER, "TEST blocker", "9002")));

        assertEquals(List.of(new Line(State.SUPERSEDED, "critical", "TEST-file:9", "TEST blocker", false,
                PULL + "#discussion_r9002", null)), summary(id).findings());
        assertEquals(0, summary(id).blocking());
    }

    /** A summary comment is no inline comment, so an inline address made from its number would lead nowhere. */
    @Test
    void aFindingInTheSummaryThreadHasNoInlineLink() throws Exception {
        String id = reviewedOnce();
        threads.markSummaryThread(review, new ThreadRef("9001"));

        assertEquals(PULL + "#discussion_r9002", summary(id).findings().getFirst().url());
        assertNull(summary(id).findings().getLast().url());
    }

    /** The factory waits with review_evidence_unreadable on the same rows, so the page never calls them clean. */
    @ParameterizedTest
    @ValueSource(strings = {"findings_json='TEST-damaged'", "open_findings_json='TEST-damaged'",
            "reconciliation_json='TEST-damaged'", "findings_json=NULL", "open_findings_json=NULL",
            "findings_json=" + THREAD_IS_AN_OBJECT, "open_findings_json=" + THREAD_IS_AN_OBJECT,
            "reconciliation_json=" + THREAD_IS_AN_OBJECT})
    void unreadableFindingsAreNeverShownAsAnEmptyReview(String damage) throws Exception {
        String id = reviewedOnce();
        assertFalse(summary(id).unreadable());
        execute("UPDATE review_status SET " + damage + " WHERE review_id=?", review);

        PullRequestFindings.Summary shown = summary(id);

        assertTrue(shown.unreadable());
        assertNull(shown.blocking(), "not zero: what blocks is not known");
        assertEquals(List.of(), shown.findings());
        assertEquals("changes_requested", shown.verdict(), "the posted verdict is still known");
    }

    @Test
    void aFirstReviewThatStillRunsHasNothingToReadYet() throws Exception {
        String id = reviewedOnce();
        execute("UPDATE review_status SET status='reviewing', findings_json=NULL, open_findings_json=NULL WHERE review_id=?", review);

        assertFalse(summary(id).unreadable());
        assertEquals(0, summary(id).blocking());
    }

    /** The review page shows the rest of the review without it, and so does the step. */
    @Test
    void anUnreadableDeferredFindingHidesNoOtherFinding() throws Exception {
        String id = reviewedOnce();
        deferred.replaceRound(new DeferredFindings.Round(review, 1, HEAD), List.of(at(30, Severity.MAJOR, "TEST kept back")));
        deferred.replaceRound(new DeferredFindings.Round(review, 2, HEAD), List.of(at(31, Severity.MAJOR, "TEST damaged")));
        assertEquals(4, summary(id).findings().size(), "readable first, so the damage below is what drops one");
        execute("UPDATE review_deferred_finding SET message='TEST-not-encrypted' WHERE round=2 AND review_id=?", review);

        PullRequestFindings.Summary shown = summary(id);

        assertEquals(List.of("TEST blocker", "TEST lesser", "TEST kept back"), messages(shown));
        assertEquals(1, shown.blocking());
        assertEquals("changes_requested", shown.verdict());
    }

    @Test
    void anItemThatDoesNotExistIsNotFound() {
        given().get("/api/work-items/work-v1-" + "0".repeat(64) + "/review").then().statusCode(404);
    }

    @Test
    void anItemWithoutADeliveryHasNoReview() throws Exception {
        String id = admit("autonomous-land", 61);

        given().get("/api/work-items/" + id + "/review").then().statusCode(200).body("review", is(nullValue()));
    }
}
