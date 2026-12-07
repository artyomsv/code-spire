package dev.codespire.revieweval;

import dev.codespire.llmcatalog.CatalogModel;

import java.util.Map;

/**
 * The input sizes above which a vendor bills a long-context rate the catalog does not hold. Source:
 * {@code ai-catalog/PRICES-REVIEW.md}, "Decisions to confirm" 1, "Long-context tiers are not modelled": OpenAI prices
 * input above 272K tokens at 2x input and cache and 1.5x output (its pricing page's "short context" is up to 272K
 * input), and Claude Haiku 5.5 prices prompts above 100,000 tokens higher. The catalog keeps one rate per type, so the
 * replay keeps every call at or below these sizes, where the catalog rates are the bill (review of PR #505).
 */
final class PriceTiers {

    /** By model id: the tiers the price review names for one model. */
    private static final Map<String, Long> BY_MODEL = Map.of("claude-haiku-5-5", 100_000L);

    /** By the catalog's provider code: the tiers the price review names for every model of a vendor. */
    private static final Map<String, Long> BY_PROVIDER = Map.of("openai", 272_000L);

    private PriceTiers() {
    }

    /** The most input tokens a call on this model may have at the catalog's rates; null when it has no other tier. */
    static Long inputLimitOf(CatalogModel entry) {
        Long byModel = BY_MODEL.get(entry.modelId());
        return byModel != null ? byModel : BY_PROVIDER.get(entry.provider());
    }
}
