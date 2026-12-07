package dev.codespire.worker.adapters;

import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.llm.LlmConfig;

/**
 * The API replay's model client, built by the review worker's own {@link WorkerLlmProvider#clientFor}: the provider
 * the credential's type selects, behind the same circuit breaker, with the product's request params and input limits.
 * It lives in the worker's package only to reach that package-private method. No credential is decrypted here: the
 * replay builds its credential in memory from the workflow's secret.
 */
public final class ReplayLlmClients {

    private ReplayLlmClients() {
    }

    /** The client for one replay run, with the product's default request timeout. */
    public static WorkerLlmProvider.LlmClient clientFor(LlmCredential credential) {
        return new WorkerLlmProvider().clientFor(credential, LlmConfig.DEFAULT_TIMEOUT);
    }
}
