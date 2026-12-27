package dev.codespire.worker.adapters;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunNamingLlmProviderTest {

    @Test
    void theUsageNamesTheRunAndKeepsItsPayer() {
        Completion answer = inRun2(new Completion("TEST-text",
                ModelUsage.of("TEST-model", 10, 5).withPaidBy("TEST-key-id"), true));

        assertEquals(2, answer.usage().run());
        assertEquals("TEST-key-id", answer.usage().paidBy());
        assertEquals("TEST-text", answer.text());
        assertTrue(answer.outputCapped(), "a dropped flag would read a cut answer as a finished one");
    }

    @Test
    void anAnswerWithNoUsageStaysWithout() {
        assertNull(inRun2(new Completion("TEST-text", null)).usage());
    }

    private static Completion inRun2(Completion answer) {
        LlmProvider delegate = new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                return CompletableFuture.completedFuture(answer);
            }
        };
        return new WorkerLlmProvider.LlmClient(delegate, new ModelParams("TEST-model", 0.2, null)).inRun(2).provider()
                .complete(new Prompt("TEST-system", "TEST-user"), new ModelParams("TEST-model", 0.2, null))
                .toCompletableFuture().join();
    }
}
