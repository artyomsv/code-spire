package dev.codespire.revieweval;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.llmcatalog.CatalogModel;
import dev.codespire.llmcatalog.CatalogPricing;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rates here are round test numbers in millicents per million tokens, not any vendor's price. */
class MeteredCallsTest {

    private static final ModelParams PARAMS = new ModelParams("TEST-model", 0.2, 1_000);
    private static final Prompt PROMPT = new Prompt("TEST system", "TEST user");

    private static ModelPrice price() {
        return ModelPrice.of(new CatalogModel("TEST-model", "openai", "TEST model", List.of(), null, null, null, null,
                null, new CatalogPricing(1_000_000L, 2_000_000L, null, null, null, null, List.of(), null, null), null));
    }

    /** Test rates on the one model the price review records with a 100,000-token tier the catalog does not hold. */
    private static ModelPrice tieredPrice() {
        return ModelPrice.of(new CatalogModel("claude-haiku-5-5", "anthropic", "TEST model", List.of(), null, null,
                null, null, null, new CatalogPricing(1_000_000L, 2_000_000L, null, null, null, null, List.of(), null,
                null), null));
    }

    @Test
    void refusesAPromptWhoseInputBoundCrossesAnUnpricedTier() {
        MeteredCalls meter = new MeteredCalls(new SpendCap(100_000_000), tieredPrice());
        Prompt large = new Prompt("TEST system", "x".repeat(100_000));

        assertThrows(ModelPrice.UnpricedTier.class, () -> meter.admit(List.of(large), PARAMS));
        meter.admit(List.of(PROMPT), PARAMS);
    }

    @Test
    void stopsTheRunWhenAReportedInputCrossesAnUnpricedTier() {
        SpendCap cap = new SpendCap(100_000_000);
        MeteredCalls meter = new MeteredCalls(cap, tieredPrice());

        meter.named("combined", new FakeProvider(ModelUsage.of("TEST-model", 100_001, 10))).complete(PROMPT, PARAMS)
                .toCompletableFuture().join();

        MeteredCalls.CallRecord call = meter.drain().getFirst();
        assertNull(call.costMillicents());
        assertEquals(MeteredCalls.UNPRICED_TIER, call.note());
        assertThrows(SpendCap.Reached.class, () -> meter.admit(List.of(PROMPT), PARAMS));
    }

    /** A provider that answers with a fixed usage, or fails as a refused request does. */
    private record FakeProvider(ModelUsage usage) implements LlmProvider {

        @Override
        public String id() {
            return "TEST-provider";
        }

        @Override
        public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
            if (usage == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("TEST refused"));
            }
            return CompletableFuture.completedFuture(new Completion("{}", usage));
        }
    }

    @Test
    void recordsEachAnsweredCallsCostIntoTheCap() {
        SpendCap cap = new SpendCap(1_000_000);
        MeteredCalls meter = new MeteredCalls(cap, price());

        meter.named("combined", new FakeProvider(ModelUsage.of("TEST-model", 1_000, 500))).complete(PROMPT, PARAMS)
                .toCompletableFuture().join();

        List<MeteredCalls.CallRecord> calls = meter.drain();
        assertEquals(1, calls.size());
        assertEquals(2_000L, calls.getFirst().costMillicents());
        assertEquals(2_000L, cap.spentMillicents());
        assertTrue(meter.drain().isEmpty(), "a drain hands each call over once");
    }

    @Test
    void countsAFailedCallsEstimateAsSpentBecauseItMayHaveBeenBilled() {
        SpendCap cap = new SpendCap(1_000_000);
        MeteredCalls meter = new MeteredCalls(cap, price());

        assertThrows(CompletionException.class, () -> meter.named("verify", new FakeProvider(null))
                .complete(PROMPT, PARAMS).toCompletableFuture().join());

        MeteredCalls.CallRecord failed = meter.drain().getFirst();
        assertTrue(failed.failed());
        assertEquals(price().estimate(List.of(PROMPT), 1_000), failed.costMillicents());
        assertEquals(failed.costMillicents(), cap.spentMillicents());
    }

    @Test
    void admitsABatchOnlyWhenItsEstimateFitsTheCap() {
        long one = price().estimate(List.of(PROMPT), 1_000);
        MeteredCalls meter = new MeteredCalls(new SpendCap(2 * one), price());

        meter.admit(List.of(PROMPT, PROMPT), PARAMS);
        assertThrows(SpendCap.Reached.class, () -> meter.admit(List.of(PROMPT, PROMPT, PROMPT), PARAMS));
    }

    @Test
    void estimatesTheDefaultOutputCapWhenTheCallSetsNone() {
        assertEquals(ModelParams.DEFAULT_MAX_OUTPUT_TOKENS,
                MeteredCalls.outputCap(new ModelParams("TEST-model", 0.2, null)));
    }
}
