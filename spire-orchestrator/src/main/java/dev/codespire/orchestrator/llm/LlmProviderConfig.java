package dev.codespire.orchestrator.llm;

import java.util.UUID;

/**
 * A resolved LLM provider for internal use: the endpoint and how to call it. It carries no key: a provider has several,
 * and {@code HarnessCredentialPool.selectForProvider} chooses one for each call.
 */
public record LlmProviderConfig(
        UUID id,
        String name,
        String type,
        String baseUrl,
        double temperature,
        Integer maxTokens,
        boolean enabled,
        boolean isDefault) {
}
