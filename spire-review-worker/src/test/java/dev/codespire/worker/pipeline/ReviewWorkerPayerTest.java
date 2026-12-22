package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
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

    /** A failed call has no usage, so the failure names the key itself. */
    @Test
    void aFailedReviewNamesTheKeyItWasSentWith() {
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

        worker.generateReview(firstReview());

        assertEquals("TEST-first-key", assertInstanceOf(ReviewFailed.class, emitted.getLast()).llmKeyId());
    }

    private LlmProvider paidBy(String keyId) {
        return new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                String text = prompt.user().contains("Prior findings")
                        ? reconcileResponse : "{\"summary\":\"s\",\"findings\":[]}";
                return CompletableFuture.completedFuture(
                        new Completion(text, ModelUsage.of("TEST-model", 1, 1).withPaidBy(keyId)));
            }
        };
    }
}
