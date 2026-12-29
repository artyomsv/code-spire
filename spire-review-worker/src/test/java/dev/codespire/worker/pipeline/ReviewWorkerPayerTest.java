package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.llm.DiffBudget;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Which API key paid is a fact of the call, so it is stored with the call's outcome: a command sent again with another
 * key is answered from the store, and names the key that paid the first time.
 */
class ReviewWorkerPayerTest extends ReviewWorkerInputLimitFixture {

    @Test
    void aReplayedReviewNamesTheKeyThatPaidTheFirstTime() {
        worker.llm = llm(paidBy("TEST-first-key"), DiffBudget.Limits.UNKNOWN);
        worker.generateReview(firstReview());
        worker.llm = llm(paidBy("TEST-second-key"), DiffBudget.Limits.UNKNOWN);

        worker.generateReview(firstReview());

        assertEquals(2, emitted.size());
        assertEquals("TEST-first-key", lastReviewGenerated().result().usage().paidBy());
    }

    @Test
    void aReplayedReconcileNamesTheKeyThatPaidTheFirstTime() {
        worker.llm = llm(paidBy("TEST-first-key"), DiffBudget.Limits.UNKNOWN);
        worker.generateReview(followUp(priorAtDemo5()));
        worker.llm = llm(paidBy("TEST-second-key"), DiffBudget.Limits.UNKNOWN);

        worker.generateReview(followUp(priorAtDemo5()));

        assertEquals(2, emitted.size());
        assertEquals("TEST-first-key", lastReviewGenerated().reconcileUsage().paidBy());
    }

    /** Run 3 is answered from the store of run 1: the answer is for run 3, and both calls are still run 1's. */
    @Test
    void aReplayInALaterRunAnswersThatRunAndKeepsTheRunThatPaid() {
        worker.llm = llm(answering(ModelUsage.of("TEST-model", 1, 1).withRun(1)), DiffBudget.Limits.UNKNOWN);
        worker.generateReview(inRun(1));
        worker.llm = llm(answering(ModelUsage.of("TEST-model", 1, 1).withRun(3)), DiffBudget.Limits.UNKNOWN);

        worker.generateReview(inRun(3));

        assertEquals(3, lastReviewGenerated().run());
        assertEquals(1, lastReviewGenerated().result().usage().run());
        assertEquals(1, lastReviewGenerated().reconcileUsage().run());
    }

    @Test
    void aFreshAnswerNamesTheRunOfItsCommand() {
        worker.llm = llm(paidBy("TEST-first-key"), DiffBudget.Limits.UNKNOWN);

        worker.generateReview(inRun(2));

        assertEquals(2, lastReviewGenerated().run());
    }

    private static GenerateReview inRun(int run) {
        return followUp(priorAtDemo5()).withAgents(
                new ReviewAgents(run, ReviewDepth.ECONOMY, ReviewAgents.DEFAULT_MAX_REPO_AGENTS));
    }

    /** A failed call has no usage, so the failure names the key itself; and its round, or a late one ends the next round. */
    @Test
    void aFailedReviewNamesTheKeyAndTheRunItWasSentWith() {
        LlmProvider failing = failingLlm(new IllegalStateException("TEST-refused"));
        worker.llm = new WorkerLlmProvider() {
            @Override
            public LlmClient forCommand(GenerateReview command) {
                return new LlmClient(failing, new ModelParams("TEST-model", 0.2, null));
            }

            @Override
            public String payerOf(GenerateReview command) {
                return "TEST-first-key";
            }
        };

        worker.generateReview(inRun(2));

        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getLast());
        assertEquals("TEST-first-key", failed.llmKeyId());
        assertEquals(2, failed.run());
    }

    private LlmProvider paidBy(String keyId) {
        return answering(ModelUsage.of("TEST-model", 1, 1).withPaidBy(keyId));
    }

    private LlmProvider answering(ModelUsage usage) {
        return new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                String text = prompt.user().contains("Prior findings")
                        ? reconcileResponse : "{\"summary\":\"s\",\"findings\":[]}";
                return CompletableFuture.completedFuture(new Completion(text, usage));
            }
        };
    }
}
