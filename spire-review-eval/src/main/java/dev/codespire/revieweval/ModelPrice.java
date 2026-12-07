package dev.codespire.revieweval;

import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.TokenCount;
import dev.codespire.contract.review.TokenType;
import dev.codespire.diff.TokenBudget;
import dev.codespire.llmcatalog.CatalogDocument;
import dev.codespire.llmcatalog.CatalogModel;
import dev.codespire.llmcatalog.CatalogPricing;
import dev.codespire.llmcatalog.CatalogValidator;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * One model's catalog prices, in millicents per million tokens, as the charge ledger applies them: each token type at
 * its own rate, a {@code notBilled} type at zero, and every line rounded down ({@code ChargeLine.metered}). A type
 * with tokens and no rate, or a usage whose split did not reconcile, has no cost: the orchestrator records such a call
 * as unpriced, and so does the replay.
 */
public final class ModelPrice {

    private static final long PER_MILLION = 1_000_000L;

    private final Map<TokenType, Long> rates;

    ModelPrice(Map<TokenType, Long> rates) {
        this.rates = new EnumMap<>(TokenType.class);
        this.rates.putAll(rates);
    }

    /** The catalog entry named {@code model} by its id or an alias. */
    public static CatalogModel entryOf(CatalogDocument catalog, String model) {
        return catalog.models().stream().filter(entry -> entry.names().contains(model)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Model " + model
                        + " is not in ai-catalog/v1/catalog.yaml,"
                        + " so its calls cannot be priced or capped"));
    }

    /** The prices of a catalog entry; refused, as the product refuses a review, without an input and an output rate. */
    public static ModelPrice of(CatalogModel entry) {
        Map<TokenType, Long> rates = new EnumMap<>(TokenType.class);
        CatalogPricing pricing = entry.pricing();
        if (pricing != null) {
            CatalogValidator.ratesByLedgerType(pricing).forEach((type, rate) -> {
                if (rate != null) {
                    rates.put(TokenType.valueOf(type), rate);
                }
            });
            pricing.notBilled().forEach(type -> rates.putIfAbsent(TokenType.valueOf(type), 0L));
        }
        if (!rates.containsKey(TokenType.INPUT) || !rates.containsKey(TokenType.OUTPUT)) {
            throw new IllegalArgumentException("Model " + entry.modelId() + " has no input or output price in the "
                    + "catalog, so its calls cannot be capped");
        }
        return new ModelPrice(rates);
    }

    /** What one call cost, or null when its usage cannot be priced. */
    public Long cost(ModelUsage usage) {
        if (usage == null || !usage.reconciled()) {
            return null;
        }
        long total = 0;
        for (TokenCount count : usage.counts()) {
            Long rate = rates.get(count.type());
            if (rate == null) {
                if (count.tokens() > 0) {
                    return null;
                }
                continue;
            }
            total += Math.multiplyExact((long) count.tokens(), rate) / PER_MILLION;
        }
        return total;
    }

    /**
     * The most these prompts can cost: each prompt's estimated input (the product's own estimate,
     * {@link TokenBudget#estimateTokens}) at the dearer of the input and cache-write rates, plus the whole output cap
     * at the dearer of the output and reasoning rates. Rounded up.
     */
    public long estimate(List<Prompt> prompts, int outputCap) {
        long inputRate = Math.max(rate(TokenType.INPUT), rate(TokenType.CACHE_WRITE));
        long outputRate = Math.max(rate(TokenType.OUTPUT), rate(TokenType.REASONING));
        long total = 0;
        for (Prompt prompt : prompts) {
            long input = (long) TokenBudget.estimateTokens(prompt.system()) + TokenBudget.estimateTokens(prompt.user())
                    + TokenBudget.estimateTokens(prompt.tail());
            total += Math.multiplyExact(input, inputRate) + Math.multiplyExact((long) outputCap, outputRate);
        }
        return Math.ceilDiv(total, PER_MILLION);
    }

    private long rate(TokenType type) {
        return rates.getOrDefault(type, 0L);
    }
}
