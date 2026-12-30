package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.llm.DiffBudget;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A command of an older round that stores its answer after a newer round of the same commit was admitted
 * (artyomsv/code-spire#783): the newer round works itself.
 */
class ReviewWorkerClaimRoundTest extends ReviewWorkerInputLimitFixture {

    private int calls;

    @Test
    void aRoundThatStartsAfreshNeverUsesALateAnswerOfAnOlderRound() {
        worker.llm = llm(counting(), DiffBudget.Limits.UNKNOWN);
        worker.generateReview(followUp(priorAtDemo5()));
        assertEquals(2, calls, "the reconcile and the review of the older round");

        worker.generateReview(inClaimRound(2));

        assertEquals(4, calls, "the newer round makes both calls itself");
    }

    @Test
    void aCommandSentAgainInTheSameClaimRoundIsNotPaidTwice() {
        worker.llm = llm(counting(), DiffBudget.Limits.UNKNOWN);
        worker.generateReview(inClaimRound(2));

        worker.generateReview(inClaimRound(2));

        assertEquals(2, calls);
        assertEquals(2, emitted.size(), "answered from the store");
    }

    private static GenerateReview inClaimRound(int round) {
        return followUp(priorAtDemo5()).withClaimRound(round);
    }

    private LlmProvider counting() {
        return new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                calls++;
                String text = prompt.user().contains("Prior findings")
                        ? reconcileResponse : "{\"summary\":\"s\",\"findings\":[]}";
                return CompletableFuture.completedFuture(new Completion(text, ModelUsage.of("TEST-model", 1, 1)));
            }
        };
    }
}
