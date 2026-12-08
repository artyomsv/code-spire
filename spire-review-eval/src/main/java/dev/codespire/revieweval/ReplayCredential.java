package dev.codespire.revieweval;

import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.llmcatalog.CatalogApiDialect;
import dev.codespire.llmcatalog.CatalogModel;

import java.util.Map;

/**
 * The credential the orchestrator would pack for a review on this model ({@code WorkerLlmCredentials.pack}), built in
 * memory: the provider's type, base URL and key, the default temperature, no max tokens (so the output cap is
 * {@link ModelParams#DEFAULT_MAX_OUTPUT_TOKENS}), the catalog entry's request dialect, its context window less that
 * cap, and no Review diff limit. The replay may send a reasoning effort other than the catalog's
 * ({@link EvalOptions#reasoningEffort}); the product has no such setting. Never printed: {@link LlmCredential#toString}
 * would show the key.
 */
final class ReplayCredential {

    /** {@code LlmProviderRows.DEFAULT_TEMPERATURE}: a provider saved without a temperature. */
    static final double DEFAULT_TEMPERATURE = 0.2;

    /** The share of an unpriced tier, in tenths, the product may size its input to (see {@link #maxInputTokens}). */
    static final long TIER_SHARE_TENTHS = 3;

    private ReplayCredential() {
    }

    /** As {@link #profile(CatalogApiDialect)}, with {@code effortOverride} sent instead when it is not null. */
    static LlmCredential of(EvalOptions.Endpoint endpoint, CatalogModel entry, String apiKey, String effortOverride) {
        return new LlmCredential(endpoint.type(), endpoint.baseUrl(), apiKey, endpoint.model(), DEFAULT_TEMPERATURE,
                null, profile(entry.api(), effortOverride), maxInputTokens(entry), null);
    }

    /**
     * The input the product may size a review to: the model's window less the output cap, and on a model with an
     * unpriced long-context tier ({@link PriceTiers}) at most {@link #TIER_SHARE_TENTHS} tenths of the tier. The
     * product clips its prompt to 75% of this in {@code chars / 3.2} tokens, so an ASCII prompt is then at most 72% of
     * the tier in UTF-8 bytes, under the replay's proven bound; denser text may still be refused before its call.
     */
    static Integer maxInputTokens(CatalogModel entry) {
        Integer window = maxInputTokens(entry.contextWindow());
        Long tier = PriceTiers.inputLimitOf(entry);
        if (tier == null) {
            return window;
        }
        int capped = (int) (tier * TIER_SHARE_TENTHS / 10);
        return window == null ? capped : Math.min(window, capped);
    }

    /** {@code CatalogEntries.profile}: the catalog's dialect, or the classic one when it names none. */
    static ModelParamProfile profile(CatalogApiDialect api) {
        if (api == null || api.outputTokenParam() == null) {
            return ModelParamProfile.legacyDefault();
        }
        return new ModelParamProfile(ModelParamProfile.OutputTokenParam.valueOf(api.outputTokenParam().name()),
                api.temperature(), api.reasoningEffort(), Map.of());
    }

    /**
     * The catalog's dialect with the replay's reasoning effort: {@code effortOverride} when it is not null, else the
     * catalog's. {@code LangChain4jLlmProvider} sends {@link ModelParamProfile#reasoningEffort} as it is.
     */
    static ModelParamProfile profile(CatalogApiDialect api, String effortOverride) {
        ModelParamProfile catalog = profile(api);
        if (effortOverride == null) {
            return catalog;
        }
        return new ModelParamProfile(catalog.outputTokenParam(), catalog.supportsTemperature(), effortOverride,
                catalog.extraParams());
    }

    /** {@code ReviewInputLimits.maxInputTokens} with no provider max tokens: null keeps the fixed budgets. */
    static Integer maxInputTokens(Long contextWindow) {
        if (contextWindow == null) {
            return null;
        }
        long input = contextWindow - ModelParams.DEFAULT_MAX_OUTPUT_TOKENS;
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, input));
    }
}
