package dev.codespire.revieweval;

import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.TokenCount;
import dev.codespire.contract.review.TokenType;
import dev.codespire.llmcatalog.CatalogDocument;
import dev.codespire.llmcatalog.CatalogModel;
import dev.codespire.llmcatalog.CatalogPricing;
import dev.codespire.llmcatalog.CatalogValidator;

import java.nio.charset.StandardCharsets;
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

    /** Tokens a chat format may spend on one message's role and delimiters; a few in practice, sixteen allowed. */
    static final long FRAMING_PER_MESSAGE = 16;

    /** Tokens a request may spend priming the reply; a few in practice, sixteen allowed. */
    static final long FRAMING_PER_REQUEST = 16;

    private final Map<TokenType, Long> rates;
    /** The most input tokens billed at these rates ({@link PriceTiers}); null when the model has no other tier. */
    private final Long inputLimit;

    ModelPrice(Map<TokenType, Long> rates, Long inputLimit) {
        this.rates = new EnumMap<>(TokenType.class);
        this.rates.putAll(rates);
        this.inputLimit = inputLimit;
    }

    /** Raised before a call whose input could pass an unpriced long-context tier; the call is not sent. */
    public static final class UnpricedTier extends RuntimeException {

        UnpricedTier(String message) {
            super(message);
        }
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
        return new ModelPrice(rates, PriceTiers.inputLimitOf(entry));
    }

    /** Refuses a prompt whose proven input bound could pass the model's unpriced tier. */
    public void checkTier(Prompt prompt) {
        long bound = inputTokenBound(prompt);
        if (inputLimit != null && bound > inputLimit) {
            throw new UnpricedTier("a prompt of up to " + bound + " input tokens could pass the " + inputLimit
                    + "-token long-context tier the catalog does not price");
        }
    }

    /** True when a call's reported input passed the model's unpriced tier, so the catalog rates understate it. */
    public boolean overTier(ModelUsage usage) {
        if (usage == null || inputLimit == null) {
            return false;
        }
        long input = (long) usage.tokensOf(TokenType.INPUT) + usage.tokensOf(TokenType.CACHED_INPUT)
                + usage.tokensOf(TokenType.CACHE_WRITE);
        return input > inputLimit;
    }

    /** What one call cost, or null when its usage cannot be priced, its input past an unpriced tier included. */
    public Long cost(ModelUsage usage) {
        if (usage == null || !usage.reconciled() || overTier(usage)) {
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
     * The most these prompts can cost: each prompt's input token bound ({@link #inputTokenBound}) at the dearer of the
     * input and cache-write rates, plus the whole output cap at the dearer of the output and reasoning rates. Rounded
     * up once for the batch.
     */
    public long estimate(List<Prompt> prompts, int outputCap) {
        long inputRate = Math.max(rate(TokenType.INPUT), rate(TokenType.CACHE_WRITE));
        long outputRate = Math.max(rate(TokenType.OUTPUT), rate(TokenType.REASONING));
        long total = 0;
        for (Prompt prompt : prompts) {
            total += Math.multiplyExact(inputTokenBound(prompt), inputRate)
                    + Math.multiplyExact((long) outputCap, outputRate);
        }
        return Math.ceilDiv(total, PER_MILLION);
    }

    /**
     * An upper bound on the input tokens a prompt is billed for. A byte-level BPE token covers at least one byte of
     * text, so a message's text is never more tokens than its UTF-8 bytes, however dense (the product's
     * {@code chars / 3.2} estimate is a clipping heuristic, and code or non-Latin text tokenizes above it). Each
     * message adds {@link #FRAMING_PER_MESSAGE} for its role and delimiters, the request {@link #FRAMING_PER_REQUEST}
     * for the reply's priming; both are generous over the few tokens chat formats spend.
     */
    static long inputTokenBound(Prompt prompt) {
        long tokens = FRAMING_PER_REQUEST;
        for (String message : new String[] {prompt.system(), prompt.user(), prompt.tail()}) {
            if (message != null) {
                tokens += message.getBytes(StandardCharsets.UTF_8).length + FRAMING_PER_MESSAGE;
            }
        }
        return tokens;
    }

    private long rate(TokenType type) {
        return rates.getOrDefault(type, 0L);
    }
}
