package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.LensAdditions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The API review path delivers a repository's lens additions in one place: the worker hands the command's additions
 * to the prompt builder (review quality increment 2b). The builder keeps an overload without them, so dropping the
 * argument still compiles; this test is what fails then.
 */
class ReviewWorkerLensAdditionsTest extends ReviewWorkerInputLimitFixture {

    @Test
    void theCommandsLensAdditionsReachTheReviewPrompt() {
        worker.generateReview(firstReview().withLensAdditions(new LensAdditions("", "", "- TEST-worker-rule", "")));

        String system = llmCalls.getLast().system();
        assertTrue(system.contains("- TEST-worker-rule"), system);
        assertTrue(system.indexOf("Rules lens:") < system.indexOf("- TEST-worker-rule"), system);
    }

    @Test
    void aCommandWithoutLensAdditionsSendsTheLensBasesAlone() {
        worker.generateReview(firstReview());

        assertFalse(llmCalls.getLast().system().contains("TEST-worker-rule"));
        assertTrue(llmCalls.getLast().system().contains("Rules lens:"));
    }
}
