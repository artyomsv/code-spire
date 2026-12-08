package dev.codespire.revieweval;

import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.llm.LangChain4jLlmProvider;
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

    /**
     * The credential for {@code options}' endpoint: the catalog entry's dialect ({@link #profile(CatalogApiDialect)})
     * with the run's {@link EvalOptions#reasoningEffort} in place of the catalog's when it is not null.
     */
    static LlmCredential of(EvalOptions options, CatalogModel entry, String apiKey) {
        EvalOptions.Endpoint endpoint = options.endpoint();
        return new LlmCredential(endpoint.type(), endpoint.baseUrl(), apiKey, endpoint.model(), DEFAULT_TEMPERATURE,
                null, profile(entry.api(), options.reasoningEffort()), maxInputTokens(entry), null);
    }

    /**
     * The reasoning effort every request of this run carries, as {@link #of} builds it: the profile's on a provider
     * type that sends one ({@link LangChain4jLlmProvider#sendsReasoningEffort}), else null, since a native request
     * leaves it out, a catalog value included. Null when nothing is sent.
     */
    static String sentEffort(EvalOptions options, CatalogModel entry) {
        return sentEffort(options.endpoint().type(), profile(entry.api(), options.reasoningEffort()));
    }

    /** The effort this run would send with no override: what a run of the catalog's effort sent on this model. */
    static String catalogEffort(EvalOptions options, CatalogModel entry) {
        return sentEffort(options.endpoint().type(), profile(entry.api()));
    }

    private static String sentEffort(String providerType, ModelParamProfile profile) {
        return LangChain4jLlmProvider.sendsReasoningEffort(providerType) ? profile.reasoningEffort() : null;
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
