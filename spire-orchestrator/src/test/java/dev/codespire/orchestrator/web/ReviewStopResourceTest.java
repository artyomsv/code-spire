package dev.codespire.orchestrator.web;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.factory.RunCommandEmitter;
import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stop review over REST (spired.dev #468), on the real aggregate, read model and run cancellation; only the run-control
 * topic is replaced, so a {@code CancelRun} is seen rather than sent.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ReviewStopResourceTest {

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    DataSource dataSource;

    private final List<RunCommand.CancelRun> cancelled = new ArrayList<>();

    @BeforeEach
    void captureRunControl() {
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override public void control(RunCommand command) { cancelled.add((RunCommand.CancelRun) command); }
            @Override public void dispatch(RunCommand command, RunTarget target) { throw new AssertionError("a stop only cancels"); }
            @Override public void dispatchReview(RunCommand command) { throw new AssertionError("a stop only cancels"); }
        }, RunCommandEmitter.class);
    }

    @Test
    @TestSecurity(user = "test-viewer", roles = "spire-viewer")
    void viewersCannotRetryPosting() {
        given().contentType("application/json").body("{}")
                .post("/api/reviews/TEST-WS/TEST-REPO/7/retry-posting").then().statusCode(403);
    }

    @Test
    void retryRequiresTheDisplayedFailureEvenForAdmins() {
        given().contentType("application/json").body("{}")
                .post("/api/reviews/TEST-WS/TEST-REPO/7/retry-posting").then().statusCode(409)
                .body(containsString("no longer current"));
    }

    /** The #468 shape: a re-run of a merged pull request left it reviewing with no run row. */
    @Test
    void aReviewingReviewOfAMergedPullRequestWithNoRunIsStopped() {
        long pr = seedInProgress();
        projection.setPrState(ReviewFixtures.reviewIdFor(pr), "MERGED");

        given().when().post(path(pr)).then().statusCode(204);

        assertEquals(ReviewState.Status.CANCELLED, lifecycle.currentState(ReviewFixtures.reviewIdFor(pr)).status());
        String note = projection.loadDetail(ReviewFixtures.WS, ReviewFixtures.REPO, pr).orElseThrow().note();
        assertTrue(note.startsWith("Stopped by test-admin at "), note);
        assertTrue(cancelled.isEmpty(), cancelled.toString());
    }

    @Test
    void aRunningReviewRunOfTheStoppedRoundIsCancelled() {
        long pr = seedInProgress();
        String runId = runningReviewRun(ReviewFixtures.reviewIdFor(pr), pr);

        given().when().post(path(pr)).then().statusCode(204);

        assertEquals(List.of(runId), cancelled.stream().map(RunCommand.CancelRun::runId).toList());
    }

    @Test
    void aFinishedReviewIs409WithTheReason() {
        long pr = ReviewFixtures.newPr();
        ReviewFixtures.seedCompletedReviewWithoutCharges(projection, pr);

        given().when().post(path(pr)).then().statusCode(409).body(containsString("not in progress"));
    }

    @Test
    @TestSecurity(user = "test-viewer", roles = "spire-viewer")
    void aViewerMayNotStopAReview() {
        long pr = seedInProgress();

        given().when().post(path(pr)).then().statusCode(403);

        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(ReviewFixtures.reviewIdFor(pr)).status());
    }

    private static String path(long pr) {
        return "/api/reviews/" + ReviewFixtures.WS + "/" + ReviewFixtures.REPO + "/" + pr + "/stop";
    }

    /** A review row in progress and its aggregate on round 1, as a re-run leaves them. */
    private long seedInProgress() {
        long pr = ReviewFixtures.newPr();
        ReviewFixtures.seedReviewingReview(projection, pr);
        lifecycle.handle(ReviewFixtures.reviewIdFor(pr), new RecordCommand.RequestReview("TESTSHA" + pr, "rerun", true));
        return pr;
    }

    /** A running review run of round 1, written as raw SQL as {@code ReviewRunCancellationTest} writes it. */
    private String runningReviewRun(String reviewId, long pr) {
        String runId = "run::github:TEST-STOP/TEST-REPO:TEST-REVIEW-" + UUID.randomUUID() + ":1";
        String sql = """
                INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status, harness, model,
                                         base_branch, base_commit, branch, kind, review_id, review_call_slot, review_pr_id,
                                         review_round)
                VALUES (?, 'github', 'TEST-STOP', 'TEST-REPO', 'TEST-SUBJECT', 1, 'running', 'TEST-harness', 'TEST-MODEL',
                        'TEST-source', ?, 'TEST-source', 'REVIEW', ?, 'TEST-slot', ?, 1)
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            ps.setString(2, "TESTSHA" + pr);
            ps.setString(3, reviewId);
            ps.setLong(4, pr);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
        return runId;
    }
}
