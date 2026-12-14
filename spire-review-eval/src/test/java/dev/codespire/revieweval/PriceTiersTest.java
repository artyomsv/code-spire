package dev.codespire.revieweval;

import dev.codespire.contract.llm.ModelParams;
import dev.codespire.llmcatalog.CatalogModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PriceTiersTest {

    private static CatalogModel entry(String modelId, String provider) {
        return new CatalogModel(modelId, provider, "TEST model", List.of(), null, 1_000_000L, null, null, null, null, null);
    }

    @Test
    void knowsTheTiersThePriceReviewRecordsAsUnmodelled() {
        assertEquals(100_000L, PriceTiers.inputLimitOf(entry("claude-haiku-5-5", "anthropic")));
        assertEquals(272_000L, PriceTiers.inputLimitOf(entry("TEST-model", "openai")));
        assertNull(PriceTiers.inputLimitOf(entry("TEST-model", "anthropic")));
    }

    @Test
    void capsTheWindowGivenToTheProductBelowAnUnpricedTier() {
        // 3/10 of the 100,000-token tier: a prompt clipped by the product's chars / 3.2 estimate at its 75% margin is
        // then at most 72,000 characters, under the tier in UTF-8 bytes for ASCII text.
        assertEquals(30_000, ReplayCredential.maxInputTokens(entry("claude-haiku-5-5", "anthropic")));
    }

    @Test
    void leavesTheWholeWindowWhenTheModelHasNoUnpricedTier() {
        assertEquals(1_000_000 - ModelParams.DEFAULT_MAX_OUTPUT_TOKENS,
                ReplayCredential.maxInputTokens(entry("TEST-model", "anthropic")));
    }
}
