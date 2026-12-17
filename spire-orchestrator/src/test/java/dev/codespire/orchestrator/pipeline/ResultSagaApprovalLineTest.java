package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.readmodel.DeferredFindings;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.COMMIT;
import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** "No further push is needed" is on a finished approval only, and the findings not posted are stored (severity ladder). */
class ResultSagaApprovalLineTest {

    private final ResultSagaVerdictFixture fx = new ResultSagaVerdictFixture();

    private static final ReviewResult RESULT = new ReviewResult(List.of(), "s", ModelUsage.of(null, 0, 0));

    private String postedSummary(ReviewResult result) {
        fx.saga().on(new ReviewGenerated(REVIEW_ID, 412L, COMMIT, result));
        return assertInstanceOf(ActionCommand.PostComments.class, fx.emitted.getLast()).findings().summary();
    }

    @Test
    void anApprovalSaysThatNoPushIsNeeded() {
        assertEquals("No further push is needed.\n\ns", postedSummary(RESULT));
    }

    @Test
    void anApprovalWithAnAgentThatDidNotFinishDoesNot() {
        assertFalse(postedSummary(RESULT.withFailedAgents(List.of(new FailedAgent("security", "TEST"))))
                .contains("No further push"));
    }

    @Test
    void anApprovalOfACutDiffDoesNot() {
        assertFalse(postedSummary(RESULT.withOmittedFiles(List.of("src/TEST-A.java"))).contains("No further push"));
    }

    @Test
    void aBlockingReviewDoesNot() {
        fx.level = Optional.of(BlockApprovalAt.MAJOR);
        fx.majorOnly = true;

        assertFalse(postedSummary(RESULT).contains("No further push"));
    }

    @Test
    void theFindingsNotPostedAreStoredForTheirRound() {
        List<Finding> kept = List.of(new Finding("src/TEST-A.java", new LineRange(3, 3), Severity.MINOR, "TEST", null));
        List<String> stored = new ArrayList<>();
        ResultSaga saga = fx.saga();
        saga.deferredFindings = new DeferredFindings() {
            @Override
            public void replaceRound(Round round, List<Finding> findings) {
                assertEquals(kept, findings);
                stored.add(round.reviewId() + "@" + round.commit());
                assertTrue(round.number() > 0, "a stored round has its number");
            }
        };

        saga.on(new ReviewGenerated(REVIEW_ID, 412L, COMMIT, RESULT.withDeferred(kept)));

        assertEquals(List.of(REVIEW_ID + "@" + COMMIT), stored);
    }
}
