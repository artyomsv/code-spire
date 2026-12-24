package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.readmodel.CountedReviewFeed;
import dev.codespire.orchestrator.readmodel.DeferredFindings;
import dev.codespire.orchestrator.readmodel.PullRequestFindings;
import dev.codespire.orchestrator.readmodel.PullRequestFindings.Line;
import dev.codespire.orchestrator.readmodel.PullRequestFindings.State;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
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
class WorkItemReviewIT extends WorkReviewFixFixture {

    private static final String PULL = "https://forge.example.test/TEST-pull/901";

    @Inject WorkItemReviewResource reviewOfItem;
    @Inject ReviewThreadView threads;
    @Inject DeferredFindings deferred;
    @Inject CountedReviewFeed feed;

    private static Finding at(int line, Severity severity, String message) {
        return new Finding("TEST-file", new LineRange(line, line), severity, message, null);
    }

    private void postedAsThread(String threadRef, int line) {
        threads.markFindingThread(review, new ThreadRef(threadRef), "TEST-file", line);
    }

    /** The review's round is the count of these rows in its stream. */
    private void postedRound(long number) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO event_log (event_id, stream_id, sequence, event_type, payload, occurred_at)"
                        + " VALUES (?, ?, ?, 'ReviewCompleted', ?, now())")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, review);
            ps.setLong(3, 9000 + number);
            ps.setBytes(4, "{}".getBytes(StandardCharsets.UTF_8));
            ps.executeUpdate();
        }
    }

    private PullRequestFindings.Summary summary(String id) {
        return reviewOfItem.get(id).review();
    }

    /** A review that asks for changes: a minor finding on line 3 and a blocker on line 9, each in its own thread. */
    private String reviewedOnce() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD, at(3, Severity.MINOR, "TEST lesser"), at(9, Severity.BLOCKER, "TEST blocker\nTEST second line"));
        postedAsThread("9001", 3);
        postedAsThread("9002", 9);
        postedRound(1);
        reviews.recordPostedVerdict(review, HEAD, ReviewVerdict.REQUEST_CHANGES, "TEST-review-ref", PULL + "#TEST-review");
        return id;
    }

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
        reviewedAt(id, FIXED, at(20, Severity.BLOCKER, "TEST new blocker"));
        reviews.recordReconciliation(review, List.of(
                new FindingVerdict("9002", "TEST-file", 9, FindingVerdict.Status.RESOLVED, "TEST fixed"),
                new FindingVerdict("9001", "TEST-file", 3, FindingVerdict.Status.STILL_OPEN, "TEST open"),
                new FindingVerdict("9003", "TEST-file", 5, FindingVerdict.Status.ACKNOWLEDGED, "TEST declined",
                        new Decline(Decline.Source.REPLY, "900123", "TEST-person")),
                new FindingVerdict("9004", "TEST-file", 6, FindingVerdict.Status.ACKNOWLEDGED, "TEST accepted")), List.of(
                new PriorFinding("TEST-file", 9, Severity.BLOCKER, "TEST blocker", "9002"),
                new PriorFinding("TEST-file", 3, Severity.MINOR, "TEST lesser", "9001"),
                new PriorFinding("TEST-file", 5, Severity.MAJOR, "TEST not wanted", "9003"),
                new PriorFinding("TEST-file", 6, Severity.NIT, "TEST as it is", "9004")));
        deferred.replaceRound(new DeferredFindings.Round(review, 2, FIXED), List.of(at(30, Severity.MAJOR, "TEST kept back")));
        postedRound(2);

        PullRequestFindings.Summary shown = summary(id);

        assertEquals(List.of(
                new Line(State.NEW, "critical", "TEST-file:20", "TEST new blocker", true, null, null),
                new Line(State.STILL_OPEN, "suggestion", "TEST-file:3", "TEST lesser", false, PULL + "#discussion_r9001", null),
                new Line(State.FIXED, "critical", "TEST-file:9", "TEST blocker", false, PULL + "#discussion_r9002", null),
                new Line(State.DECLINED, "warning", "TEST-file:5", "TEST not wanted", false, PULL + "#discussion_r9003", null),
                new Line(State.ACKNOWLEDGED, "nit", "TEST-file:6", "TEST as it is", false, PULL + "#discussion_r9004", null),
                new Line(State.NOT_POSTED, "warning", "TEST-file:30", "TEST kept back", false, null, 2)),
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

    /** The review page shows the rest of the review without them, and so does the step. */
    @Test
    void anUnreadableDeferredFindingHidesNoOtherFinding() throws Exception {
        String id = reviewedOnce();
        deferred.replaceRound(new DeferredFindings.Round(review, 1, HEAD), List.of(at(30, Severity.MAJOR, "TEST kept back")));
        assertEquals(3, summary(id).findings().size(), "readable first, so the damage below is what drops it");
        execute("UPDATE review_deferred_finding SET message='TEST-not-encrypted' WHERE review_id=?", review);

        PullRequestFindings.Summary shown = summary(id);

        assertEquals(List.of("TEST blocker", "TEST lesser"), shown.findings().stream().map(Line::message).toList());
        assertEquals(1, shown.blocking());
        assertEquals("changes_requested", shown.verdict());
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

    @Override
    @AfterEach
    void cleanWork() throws Exception {
        if (review != null) {
            execute("DELETE FROM event_log WHERE stream_id=?", review);
            execute("DELETE FROM review_thread WHERE review_id=?", review);
            execute("DELETE FROM review_deferred_finding WHERE review_id=?", review);
        }
        super.cleanWork();
    }
}
