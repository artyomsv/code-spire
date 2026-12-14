package dev.codespire.revieweval;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.TokenBudget;
import dev.codespire.diff.UnifiedDiffParser;
import dev.codespire.llm.DiffBudget;
import dev.codespire.llm.ReviewPromptBuilder;
import dev.codespire.llmcatalog.CatalogModel;
import dev.codespire.llmcatalog.CatalogPricing;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import dev.codespire.worker.pipeline.ApiReplayPipeline;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The spend gate refuses a review call before it is sent when the prompt's text is dense: a pull request description
 * of euro signs tokenizes far above the character heuristic ({@code chars / 3.2}), so a cap the heuristic would pass
 * must refuse it. Rates are round test numbers in millicents per million tokens, not any vendor's price.
 */
class ReplaySpendGateTest {

    private static final ModelParams PARAMS = new ModelParams("TEST-model", 0.2, 1_000);
    private static final String HEAD = "0123456789abcdef0123456789abcdef01234567";

    /** A provider that counts the calls it was sent and answers an empty review. */
    private static final class CountingProvider implements LlmProvider {

        final AtomicInteger calls = new AtomicInteger();

        @Override
        public String id() {
            return "TEST-provider";
        }

        @Override
        public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(new Completion("{\"summary\": \"TEST\", \"findings\": []}",
                    ModelUsage.of("TEST-model", 1, 1)));
        }
    }

    private static ModelPrice price() {
        return ModelPrice.of(new CatalogModel("TEST-model", "openai", "TEST model", List.of(), null, null, null, null,
                null, new CatalogPricing(1_000_000L, 1_000_000L, null, null, null, null, List.of(), null, null), null));
    }

    private static ApiReplayPipeline.Head head() {
        PullRequest pr = new PullRequest(new RepoRef("TEST-owner", "TEST-repo"), 1, "TEST title",
                "€".repeat(2_000), "", "master", HEAD, Author.of("", "", ""), "");
        return new ApiReplayPipeline.Head(pr, new Diff(HEAD, List.of(), false), List.of());
    }

    /** The prompt the Economy review call sends for {@link #head()}, built as the pipeline builds it. */
    private static Prompt reviewPrompt() {
        ApiReplayPipeline.Head head = head();
        return ReviewPromptBuilder.buildWithAdditions(new ReviewPromptBuilder.ReviewInput(head.pr(),
                head.diff().files(), head.context(), List.of()), ReviewPromptBuilder.review(null, LensAdditions.NONE),
                new WorkerLlmProvider.LlmClient(null, PARAMS).limits()).prompt();
    }

    private static ApiReplayPipeline pipeline(CountingProvider provider, long capMillicents) {
        WorkerLlmProvider.LlmClient client = new WorkerLlmProvider.LlmClient(provider, PARAMS);
        return new ApiReplayPipeline(new ApiReplayPipeline.Setup(client, ReviewDepth.ECONOMY, false),
                new MeteredCalls(new SpendCap(capMillicents), price()));
    }

    @Test
    void refusesADenseCallTheCharacterHeuristicWouldHavePassed() {
        Prompt prompt = reviewPrompt();
        long heuristicTokens = (long) TokenBudget.estimateTokens(prompt.system())
                + TokenBudget.estimateTokens(prompt.user());
        // What the character heuristic would have estimated, with a margin: input and output at 1,000,000 each.
        long heuristicEstimate = Math.ceilDiv((heuristicTokens + 1_000L) * 1_000_000L, 1_000_000L);
        long cap = heuristicEstimate + 100;
        assertTrue(price().estimate(List.of(prompt), 1_000) > cap, "the bound must sit above the heuristic here");
        CountingProvider provider = new CountingProvider();

        assertThrows(SpendCap.Reached.class, () -> pipeline(provider, cap).review(head()));

        assertEquals(0, provider.calls.get(), "refused before the call was sent");
    }

    @Test
    void refusesAPromptAboveAnUnpricedTierBeforeItIsSent() {
        StringBuilder diff = new StringBuilder("diff --git a/TEST.txt b/TEST.txt\n--- a/TEST.txt\n+++ b/TEST.txt\n")
                .append("@@ -0,0 +1,4000 @@\n");
        for (int i = 0; i < 4_000; i++) {
            diff.append("+TEST line ").append(i).append(" of a large added file\n");
        }
        PullRequest pr = head().pr();
        ApiReplayPipeline.Head large = new ApiReplayPipeline.Head(pr,
                new Diff(HEAD, UnifiedDiffParser.parse(diff.toString()), false), List.of());
        // A window the product would fill: without the replay's cap the whole diff goes in.
        WorkerLlmProvider.LlmClient client = new WorkerLlmProvider.LlmClient(new CountingProvider(), PARAMS,
                new DiffBudget.Limits(1_000_000, null));
        CountingProvider provider = (CountingProvider) client.provider();
        ApiReplayPipeline pipeline = new ApiReplayPipeline(new ApiReplayPipeline.Setup(client, ReviewDepth.ECONOMY,
                false), new MeteredCalls(new SpendCap(100_000_000), tieredPrice()));

        assertThrows(ModelPrice.UnpricedTier.class, () -> pipeline.review(large));

        assertEquals(0, provider.calls.get(), "refused before the call was sent");
    }

    /** Test rates on the one model the price review records with a 100,000-token tier the catalog does not hold. */
    private static ModelPrice tieredPrice() {
        return ModelPrice.of(new CatalogModel("claude-haiku-5-5", "anthropic", "TEST model", List.of(), null, null,
                null, null, null, new CatalogPricing(1_000_000L, 1_000_000L, null, null, null, null, List.of(), null,
                null), null));
    }

    @Test
    void sendsTheCallWhenTheBoundFitsTheCap() {
        CountingProvider provider = new CountingProvider();
        long cap = price().estimate(List.of(reviewPrompt()), 1_000);

        pipeline(provider, cap).review(head());

        assertEquals(1, provider.calls.get());
    }
}
