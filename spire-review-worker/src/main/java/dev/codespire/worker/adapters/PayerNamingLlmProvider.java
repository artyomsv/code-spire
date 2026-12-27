package dev.codespire.worker.adapters;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;

import java.util.concurrent.CompletionStage;

/**
 * Names the API key a call was sent with in the call's usage. Every outcome a worker stores and every event that is
 * charged carries the usage, so this one place makes a charge, and a replay's, name the key that really paid.
 */
final class PayerNamingLlmProvider implements LlmProvider {

    private final LlmProvider delegate;
    private final String keyId;

    PayerNamingLlmProvider(LlmProvider delegate, String keyId) {
        this.delegate = delegate;
        this.keyId = keyId;
    }

    @Override
    public String id() {
        return delegate.id();
    }

    @Override
    public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
        return delegate.complete(prompt, params).thenApply(this::named);
    }

    private Completion named(Completion completion) {
        ModelUsage usage = completion.usage();
        return usage == null ? completion
                : new Completion(completion.text(), usage.withPaidBy(keyId), completion.outputCapped());
    }
}
