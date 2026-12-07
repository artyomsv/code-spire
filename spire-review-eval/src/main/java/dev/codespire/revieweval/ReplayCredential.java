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
 * cap, and no Review diff limit. Never printed: {@link LlmCredential#toString} would show the key.
 */
final class ReplayCredential {

    /** {@code LlmProviderRows.DEFAULT_TEMPERATURE}: a provider saved without a temperature. */
    static final double DEFAULT_TEMPERATURE = 0.2;

    private ReplayCredential() {
    }

    static LlmCredential of(EvalOptions.Endpoint endpoint, CatalogModel entry, String apiKey) {
        return new LlmCredential(endpoint.type(), endpoint.baseUrl(), apiKey, endpoint.model(), DEFAULT_TEMPERATURE,
                null, profile(entry.api()), maxInputTokens(entry.contextWindow()), null);
    }

    /** {@code CatalogEntries.profile}: the catalog's dialect, or the classic one when it names none. */
    static ModelParamProfile profile(CatalogApiDialect api) {
        if (api == null || api.outputTokenParam() == null) {
            return ModelParamProfile.legacyDefault();
        }
        return new ModelParamProfile(ModelParamProfile.OutputTokenParam.valueOf(api.outputTokenParam().name()),
                api.temperature(), api.reasoningEffort(), Map.of());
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
