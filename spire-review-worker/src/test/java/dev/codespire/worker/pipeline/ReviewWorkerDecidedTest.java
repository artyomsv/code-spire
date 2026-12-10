package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A later review is told the pull request's closed findings, so it does not raise them again (declined findings). */
class ReviewWorkerDecidedTest extends ReviewWorkerInputLimitFixture {

    @Test
    void aReviewWithNothingOpenListsTheDeclinedFindingAsAlreadyReported() {
        PriorRun prior = new PriorRun("aaa1111111111111111111111111111111111111", null, List.of())
                .withDecided(List.of(new DecidedFinding("src/A.java", 4, Severity.MAJOR, "TEST-DECLINED",
                        FindingVerdict.Status.ACKNOWLEDGED, "TEST-REASON intended")));

        worker.generateReview(followUp(prior));

        assertEquals(1, llmCalls.size(), "nothing open: no reconcile, one review call");
        String user = llmCalls.getFirst().user();
        assertTrue(user.contains("- src/A.java:4 — TEST-DECLINED (declined: TEST-REASON intended)"), user);
    }
}
