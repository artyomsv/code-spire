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

class PayerNamingLlmProviderTest {

    @Test
    void theUsageNamesTheKeyAndTheRestOfTheAnswerIsUnchanged() {
        Completion answer = named(new Completion("TEST-text", ModelUsage.of("TEST-model", 10, 5), true));

        assertEquals("TEST-key-id", answer.usage().paidBy());
        assertEquals(15, answer.usage().reportedTotal());
        assertEquals("TEST-text", answer.text());
        assertTrue(answer.outputCapped(), "a dropped flag would read a cut answer as a finished one");
    }

    @Test
    void anAnswerWithNoUsageStaysWithout() {
        assertNull(named(new Completion("TEST-text", null)).usage());
    }

    private static Completion named(Completion answer) {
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
        return new PayerNamingLlmProvider(delegate, "TEST-key-id")
                .complete(new Prompt("TEST-system", "TEST-user"), new ModelParams("TEST-model", 0.2, null))
                .toCompletableFuture().join();
    }
}
