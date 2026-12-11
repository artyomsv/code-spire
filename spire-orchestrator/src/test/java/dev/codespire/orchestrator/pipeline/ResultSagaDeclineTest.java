package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.COMMIT;
import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** Round-aware re-review, slice 3: what the saga posts about declined findings. */
class ResultSagaDeclineTest {

    private static final DecidedFinding WITHDRAWN = new DecidedFinding("t-1", "src/A.java", 4, Severity.MAJOR,
            "TEST leak", FindingVerdict.Status.ACKNOWLEDGED, "Withdrawn after a reply.",
            new Decline(Decline.Source.REPLY, "TEST-dev", "dev"));

    private final ResultSagaVerdictFixture fx = new ResultSagaVerdictFixture();

    private ActionCommand.PostComments post(List<FindingVerdict> verdicts) {
        fx.saga().on(new ReviewGenerated(REVIEW_ID, 412L, COMMIT,
                new ReviewResult(List.of(), "s", ModelUsage.of(null, 0, 0)), verdicts, null));
        return assertInstanceOf(ActionCommand.PostComments.class, fx.emitted.getLast());
    }

    @Test
    void thePostCarriesTheDeclinedList() {
        fx.prior = new PriorRun(COMMIT, "sum-prior-1", List.of()).withDecided(List.of(WITHDRAWN));

        assertEquals(List.of(WITHDRAWN), post(List.of()).declined());
    }

    /** A reconcile that started before the withdrawal judged the thread still open: that verdict is dropped. */
    @Test
    void aReviewInFlightDoesNotReopenAWithdrawnFinding() {
        fx.prior = new PriorRun(COMMIT, "sum-prior-1", List.of()).withDecided(List.of(WITHDRAWN));
        FindingVerdict stale = new FindingVerdict("t-1", "src/A.java", 4, FindingVerdict.Status.STILL_OPEN, "TEST");
        FindingVerdict other = new FindingVerdict("t-2", "src/B.java", 9, FindingVerdict.Status.RESOLVED, "TEST");

        assertEquals(List.of(other), post(List.of(stale, other)).verdicts());
    }
}
