package dev.codespire.revieweval;

import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.TokenCount;
import dev.codespire.contract.review.TokenType;
import dev.codespire.llmcatalog.CatalogDocument;
import dev.codespire.llmcatalog.CatalogModel;
import dev.codespire.llmcatalog.CatalogPricing;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rates here are round test numbers in millicents per million tokens, not any vendor's price. */
class ModelPriceTest {

    private static final long INPUT = 1_000_000L;
    private static final long OUTPUT = 2_000_000L;
    private static final long CACHE_WRITE = 1_500_000L;

    private static CatalogModel model(CatalogPricing pricing) {
        return new CatalogModel("TEST-model", "openai", "TEST model", List.of("TEST-alias"), null, 100_000L, 10_000L,
                null, null, pricing, null);
    }

    private static CatalogPricing pricing(Long output, List<String> notBilled) {
        return new CatalogPricing(INPUT, output, null, CACHE_WRITE, null, null, notBilled, null, null);
    }

    @Test
    void pricesEachTokenTypeAtItsRateRoundedDownPerLine() {
        ModelPrice price = ModelPrice.of(model(pricing(OUTPUT, List.of())));
        ModelUsage usage = new ModelUsage("TEST-model", List.of(new TokenCount(TokenType.INPUT, 1_500),
                new TokenCount(TokenType.OUTPUT, 333)), 1_833, true);

        // 1,500 x 1,000,000 / 1M = 1,500; 333 x 2,000,000 / 1M = 666.
        assertEquals(2_166L, price.cost(usage));
    }

    @Test
    void aNotBilledTypeCostsNothing() {
        ModelPrice price = ModelPrice.of(model(pricing(OUTPUT, List.of("REASONING"))));
        ModelUsage usage = new ModelUsage("TEST-model", List.of(new TokenCount(TokenType.INPUT, 1_000),
                new TokenCount(TokenType.REASONING, 5_000)), 6_000, true);

        assertEquals(1_000L, price.cost(usage));
    }

    @Test
    void aUsageThatCannotBePricedHasNoCost() {
        ModelPrice price = ModelPrice.of(model(pricing(OUTPUT, List.of())));
        ModelUsage unreconciled = new ModelUsage("TEST-model", List.of(new TokenCount(TokenType.TOTAL, 10)), 10, false);
        ModelUsage unpricedType = new ModelUsage("TEST-model", List.of(new TokenCount(TokenType.CACHED_INPUT, 10)), 10,
                true);

        assertNull(price.cost(unreconciled));
        assertNull(price.cost(unpricedType));
        assertNull(price.cost(null));
    }

    /** Four euro signs: 4 characters, 12 UTF-8 bytes. */
    private static final String EUROS = "€€€€";

    @Test
    void boundsTheInputByItsUtf8BytesPlusEachMessagesFraming() {
        // 12 + 4 + 2 bytes, three messages at 16 and the request at 16.
        assertEquals(18 + 3 * 16 + 16, ModelPrice.inputTokenBound(new Prompt(EUROS, "TEST", "é")));
        // No tail: two messages.
        assertEquals(16 + 2 * 16 + 16, ModelPrice.inputTokenBound(new Prompt(EUROS, "TEST")));
    }

    @Test
    void boundsDenseTextAboveTheCharacterHeuristic() {
        String dense = "€".repeat(1_000);

        // chars / 3.2 would say 313 tokens; a tokenizer may spend one token per byte, 3,000 here.
        assertTrue(ModelPrice.inputTokenBound(new Prompt(dense, "")) >= 3_000);
    }

    @Test
    void estimatesTheDearerInputRateOnTheBoundAndTheWholeOutputCap() {
        ModelPrice price = ModelPrice.of(model(pricing(OUTPUT, List.of())));
        Prompt prompt = new Prompt(EUROS, "TEST", "é");

        // 82 input tokens at the cache-write 1,500,000 = 123,000,000; 1,000 output at 2,000,000 = 2,000,000,000.
        assertEquals(2_123L, price.estimate(List.of(prompt), 1_000));
        // Each prompt is counted, and the batch is rounded up once.
        assertEquals(4_246L, price.estimate(List.of(prompt, prompt), 1_000));
    }

    @Test
    void refusesAModelWithoutAnOutputPrice() {
        assertThrows(IllegalArgumentException.class, () -> ModelPrice.of(model(pricing(null, List.of()))));
    }

    @Test
    void findsAModelByItsAlias() {
        CatalogModel entry = model(pricing(OUTPUT, List.of()));
        CatalogDocument catalog = new CatalogDocument(List.of(), List.of(entry));

        assertSame(entry, ModelPrice.entryOf(catalog, "TEST-alias"));
        assertThrows(IllegalArgumentException.class, () -> ModelPrice.entryOf(catalog, "TEST-missing"));
    }
}
