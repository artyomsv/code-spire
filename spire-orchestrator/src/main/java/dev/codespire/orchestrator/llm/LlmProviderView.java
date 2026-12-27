package dev.codespire.orchestrator.llm;

import java.time.Instant;

/**
 * A registered LLM provider as the API returns it.
 *
 * @param usableKeys how many of its keys can pay for a call now; 0 while the provider is switched off
 */
public record LlmProviderView(
        String id,
        String name,
        String type,
        String baseUrl,
        double temperature,
        Integer maxTokens,
        int usableKeys,
        boolean enabled,
        boolean isDefault,
        Instant createdAt) {
}
