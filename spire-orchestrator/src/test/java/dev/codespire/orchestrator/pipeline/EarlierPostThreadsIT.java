package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two rounds of one commit report the same line, and the first one's post comes late (artyomsv/code-spire#783). */
@QuarkusTest
class EarlierPostThreadsIT {

    private static final String PATH = "src/TEST.java";
    private static final int LINE = 10;

    @Inject
    ResultSaga saga;

    @Inject
    PostPendingStore posts;

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    FindingProjection findings;

    private long pr;
    private String reviewId;
    private String commit;

    @BeforeEach
    void startTheFirstRound() {
        pr = ReviewFixtures.newPr();
        reviewId = ReviewFixtures.reviewIdFor(pr);
        commit = "TESTSHA" + pr;
        ReviewFixtures.seedReviewingReview(projection, pr);
        startRound(1);
    }

    @Test
    void givesEachThreadTheFindingOfItsOwnRound() {
        String first = token();
        startRound(2);

        saga.on(posted("TEST-thread-1", first));
        saga.on(posted("TEST-thread-1", first));
        PostComments pending = new PostComments(reviewId, ReviewFixtures.REPO_REF, pr, commit,
                new ReviewResult(List.of(), "TEST-summary", ModelUsage.of("TEST-model", 1, 1)), null)
                .withRunToken(token());
        assertTrue(posts.hold(pending));
        posts.dispatched(PostRun.of(pending));
        saga.on(posted("TEST-thread-2", token()));

        assertEquals(1, roundOf("TEST-thread-1"));
        assertEquals(2, roundOf("TEST-thread-2"));
    }

    /** The post names no round, so with two that wait for a thread nobody can tell which one it is. */
    @Test
    void givesALateThreadNoFindingWhenTwoEarlierRoundsWait() {
        String first = token();
        startRound(2);
        startRound(3);

        saga.on(posted("TEST-thread-1", first));

        assertTrue(findings.findByThread(reviewId, "TEST-thread-1").isEmpty());
    }

    private void startRound(int round) {
        lifecycle.handle(reviewId, new RecordCommand.RequestReview(commit, ReviewRerunService.RERUN, round > 1));
        projection.markRerunStarted(reviewId, round);
        findings.recordGenerated(reviewId, round, commit, List.of(
                new Finding(PATH, new LineRange(LINE, LINE), Severity.MAJOR, FindingCategory.NAMING, "TEST-finding", null)));
    }

    private int roundOf(String thread) {
        return findings.findByThread(reviewId, thread).orElseThrow().round();
    }

    private String token() {
        return projection.runTokenOf(reviewId).orElseThrow();
    }

    private CommentsPosted posted(String thread, String runToken) {
        return new CommentsPosted(reviewId, pr, commit, "TEST-summary",
                List.of(new CommentsPosted.PostedInline(thread, PATH, LINE)), List.of()).withRunToken(runToken);
    }
}
