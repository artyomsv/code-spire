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

    /** Round-aware re-review, slice 3: the model raised a declined finding again; it is dropped and named. */
    @Test
    void aMatchingFindingIsDroppedAndNamed() {
        worker.llm = llm(new dev.codespire.contract.port.LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public java.util.concurrent.CompletionStage<dev.codespire.contract.llm.Completion> complete(
                    dev.codespire.contract.llm.Prompt prompt, dev.codespire.contract.llm.ModelParams params) {
                return java.util.concurrent.CompletableFuture.completedFuture(new dev.codespire.contract.llm.Completion(
                        "{\"summary\":\"s\",\"findings\":[{\"path\":\"src/A.java\",\"line\":2,\"endLine\":2,"
                                + "\"severity\":\"MAJOR\",\"message\":\"TEST-DECLINED cache never cleared\","
                                + "\"scenario\":\"TEST a failed write\"}]}",
                        dev.codespire.contract.review.ModelUsage.of("m", 1, 1)));
            }
        }, dev.codespire.llm.DiffBudget.Limits.UNKNOWN);
        PriorRun prior = new PriorRun("aaa1111111111111111111111111111111111111", null, List.of())
                .withDecided(List.of(new DecidedFinding("TEST-thread-1", "src/A.java", 3, Severity.MAJOR,
                        "TEST-DECLINED cache never cleared", FindingVerdict.Status.ACKNOWLEDGED, "TEST-REASON",
                        new dev.codespire.contract.review.Decline(dev.codespire.contract.review.Decline.Source.REPLY,
                                "TEST-dev", "dev"))));

        worker.generateReview(followUp(prior));

        assertEquals(List.of(), lastReviewGenerated().result().findings());
        assertEquals(1, lastReviewGenerated().result().declinedMatched().size());
    }
}
