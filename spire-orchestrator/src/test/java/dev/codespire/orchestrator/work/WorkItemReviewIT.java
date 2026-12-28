package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.readmodel.CountedReviewFeed;
import dev.codespire.orchestrator.readmodel.DeferredFindings;
import dev.codespire.orchestrator.readmodel.PullRequestFindings;
import dev.codespire.orchestrator.readmodel.PullRequestFindings.Line;
import dev.codespire.orchestrator.readmodel.PullRequestFindings.State;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the work item page shows of the item's pull request and its newest review (artyomsv/code-spire#624). */
@QuarkusTest
@TestSecurity(user = "TEST-review-viewer", roles = "spire-viewer")
class WorkItemReviewIT extends WorkItemReviewFixture {
    /** Longer than one line of the page: the answer has all of it, and only the page's style cuts it. */
    private static final String MORE = "\n\nTEST second paragraph " + "x".repeat(300);
    private static final String NEW_BLOCKER = "TEST new blocker" + MORE;
    private static final String KEPT_BACK = "TEST kept back" + MORE;
    private static final String AS_IT_IS = "TEST as it is" + MORE;


    @Inject CountedReviewFeed feed;

    @Test
    void anItemHasItsPullRequestFromTheDelivery() throws Exception {
        String id = delivered(61);

        assertEquals(901, resource.get(id).pullRequest().number());
        assertEquals(PULL, resource.get(id).pullRequest().url());
        assertNull(summary(id), "the reviewer has not seen it");
        assertNull(DeliveredPullRequest.of(store.history(id).subList(0, 1)), "nothing was delivered then");
    }

    /** A new build starts without an execution, and the pull request is still on the forge; another attempt has its own. */
    @Test
    void thePullRequestStaysWhileALaterBuildRunsAndNotInANewAttempt() throws Exception {
        String id = delivered(61);
        List<EventEnvelope> history = store.history(id);
        WorkItemEvent last = (WorkItemEvent) history.getLast().payload();

        List<EventEnvelope> building = new ArrayList<>(history);
        building.add(next(id, last.decision(last.policyRevision(), last.authority(), last.policy(), "build", "active",
                "phase_started", "TEST-build-started", null, last.progress().withExecution(null))));
        assertEquals(901, DeliveredPullRequest.of(building).number());

        List<EventEnvelope> readmitted = new ArrayList<>(history);
        readmitted.add(next(id, last.readmit()));
        assertNull(DeliveredPullRequest.of(readmitted), "the earlier attempt's pull request is not this one's");
    }

    private static EventEnvelope next(String id, WorkItemEvent event) {
        return EventEnvelope.domain(id, 9999, "TEST-next", null, event);
    }

    @Test
    void theFindingsAreListedBlockingFirstWithTheirLinks() throws Exception {
        String id = reviewedOnce();
        int history = store.history(id).size();

        PullRequestFindings.Summary shown = summary(id);

        assertEquals(List.of(
                new Line(State.NEW, "critical", "TEST-file:9", "TEST blocker", true, PULL + "#discussion_r9002", null),
                new Line(State.NEW, "suggestion", "TEST-file:3", "TEST lesser", false, PULL + "#discussion_r9001", null)),
                shown.findings());
        assertEquals("changes_requested", shown.verdict());
        assertEquals(1, shown.round());
        assertEquals(PULL + "#TEST-review", shown.url());
        assertEquals(901, shown.pr());
        assertEquals("BLOCKER", shown.blockApprovalAt());
        assertEquals(1, shown.blocking());
        assertEquals(history, store.history(id).size(), "a read writes nothing");
        assertFalse(mapper.writeValueAsString(store.history(id)).contains("TEST blocker"),
                "a finding is never copied into the item's history");
    }

    /** The rule is the repository's, so the count is the one the verdict and the land gate use. */
    @Test
    void whatBlocksFollowsTheRepositorysLevel() throws Exception {
        String id = reviewedOnce();
        execute("UPDATE repository SET block_approval_at='MINOR' WHERE id=?", repository);

        PullRequestFindings.Summary shown = summary(id);

        assertEquals("MINOR", shown.blockApprovalAt());
        assertEquals(2, shown.blocking());
        assertEquals(reviews.openBlocking(review, BlockingRule.at(BlockApprovalAt.MINOR)), shown.blocking());
        assertEquals(List.of(true, true), shown.findings().stream().map(Line::blocking).toList());
    }

    @Test
    void aReReviewSaysWhatBecameOfEachFinding() throws Exception {
        String id = reviewedOnce();
        reviewedAt(id, FIXED, at(20, Severity.BLOCKER, NEW_BLOCKER));
        reviews.recordReconciliation(review, List.of(
                new FindingVerdict("9002", "TEST-file", 9, FindingVerdict.Status.RESOLVED, "TEST fixed"),
                new FindingVerdict("9001", "TEST-file", 3, FindingVerdict.Status.STILL_OPEN, "TEST open"),
                new FindingVerdict("9003", "TEST-file", 5, FindingVerdict.Status.ACKNOWLEDGED, "TEST declined",
                        new Decline(Decline.Source.REPLY, "900123", "TEST-person")),
                new FindingVerdict("9004", "TEST-file", 6, FindingVerdict.Status.ACKNOWLEDGED, "TEST accepted")), List.of(
                new PriorFinding("TEST-file", 9, Severity.BLOCKER, "TEST blocker", "9002"),
                new PriorFinding("TEST-file", 3, Severity.MINOR, "TEST lesser", "9001"),
                new PriorFinding("TEST-file", 5, Severity.MAJOR, "TEST not wanted", "9003"),
                new PriorFinding("TEST-file", 6, Severity.NIT, AS_IT_IS, "9004")));
        deferred.replaceRound(new DeferredFindings.Round(review, 2, FIXED), List.of(at(30, Severity.MAJOR, KEPT_BACK)));
        postedRound(2);

        PullRequestFindings.Summary shown = summary(id);

        assertEquals(List.of(
                new Line(State.NEW, "critical", "TEST-file:20", NEW_BLOCKER, true, null, null),
                new Line(State.STILL_OPEN, "suggestion", "TEST-file:3", "TEST lesser", false, PULL + "#discussion_r9001", null),
                new Line(State.FIXED, "critical", "TEST-file:9", "TEST blocker", false, PULL + "#discussion_r9002", null),
                new Line(State.DECLINED, "warning", "TEST-file:5", "TEST not wanted", false, PULL + "#discussion_r9003", null),
                new Line(State.ACKNOWLEDGED, "nit", "TEST-file:6", AS_IT_IS, false, PULL + "#discussion_r9004", null),
                new Line(State.NOT_POSTED, "warning", "TEST-file:30", KEPT_BACK, false, null, 2)),
                shown.findings());
        assertEquals(2, shown.round());
        assertEquals(1, shown.blocking(), "only an open finding blocks");
        assertNull(shown.verdict(), "a new run has no posted verdict yet");
    }

    /** A line flagged again after its finding was fixed: the new finding never links to the fixed one's comment. */
    @Test
    void aFindingOnAFixedFindingsLineDoesNotBorrowItsComment() throws Exception {
        String id = reviewedOnce();
        reviewedAt(id, FIXED, at(9, Severity.BLOCKER, "TEST another blocker"));
        reviews.recordReconciliation(review,
                List.of(new FindingVerdict("9002", "TEST-file", 9, FindingVerdict.Status.RESOLVED, "TEST fixed")),
                List.of(new PriorFinding("TEST-file", 9, Severity.BLOCKER, "TEST blocker", "9002")));

        assertNull(summary(id).findings().getFirst().url());

        postedAsThread("9005", 9);
        assertEquals(PULL + "#discussion_r9005", summary(id).findings().getFirst().url());
    }

    /** Pull request numbers repeat between repositories, and a finding may quote its repository's source. */
    @Test
    void anotherRepositorysPullRequestOfTheSameNumberIsNeverShown() throws Exception {
        String id = reviewedOnce();
        UUID other = UUID.randomUUID();
        RepoRef otherRepo = new RepoRef("TEST-other-" + other, "TEST-repo");
        String otherReview = ReviewIds.reviewId(otherRepo, 901);
        try {
            executeWith("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug)"
                    + " VALUES (?, 'github', 'https://TEST-other.invalid', ?, ?)", other, otherRepo.workspace(), otherRepo.slug());
            assertTrue(reviews.claimRepository(otherReview, other, otherRepo, 901));
            reviews.recordOpenFindings(otherReview, new ReviewResult(List.of(at(1, Severity.BLOCKER, "TEST other repository")),
                    "TEST other review", ModelUsage.of("TEST-review-model", 1, 1), false, false), List.of(), List.of());
            executeWith("UPDATE review_status SET updated_at = now() + interval '1 hour' WHERE review_id = ?", otherReview);

            PullRequestFindings.Summary shown = summary(id);

            assertEquals(review, shown.id());
            assertEquals(List.of("TEST blocker", "TEST lesser"), shown.findings().stream().map(Line::message).toList());
        } finally {
            execute("DELETE FROM review_status WHERE review_id=?", otherReview);
            execute("DELETE FROM repository WHERE id=?", other);
        }
    }

    /** The verdict and the links are written last, so each of those writes tells the open pages to read again. */
    @Test
    void aPostedReviewIsAnnouncedOnTheReviewsFeed() throws Exception {
        reviewedOnce();
        List<String> changed = new ArrayList<>();
        ReviewProjection recording = feed.projection(changed);

        recording.recordPosted(review, HEAD, "TEST-summary", null);
        assertEquals(List.of(review), changed);
        recording.recordPostedVerdict(review, HEAD, ReviewVerdict.APPROVE, "TEST-review-ref", PULL);
        assertEquals(List.of(review, review), changed);
    }

    @Test
    void aViewerReadsItOverHttpAndAnUnknownItemIsNotFound() throws Exception {
        String id = reviewedOnce();

        given().get("/api/work-items/" + id + "/review").then().statusCode(200)
                .body("review.id", is(review), "review.findings[0].state", is("new"), "review.findings[0].sev", is("critical"),
                        "review.findings[0].round", nullValue());
        given().get("/api/work-items/TEST-no-such-item/review").then().statusCode(404);
    }
}
