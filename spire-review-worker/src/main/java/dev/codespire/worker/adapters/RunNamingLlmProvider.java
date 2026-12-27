package dev.codespire.worker.adapters;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;

import java.util.concurrent.CompletionStage;

/**
 * Names the review run a call was sent for in the call's usage, beside its payer ({@link PayerNamingLlmProvider}) and
 * for the same reason: the usage is stored with the outcome. A later run on the same commit that is answered from the
 * store is then charged as the call it is, and not as a second one.
 */
final class RunNamingLlmProvider implements LlmProvider {

    private final LlmProvider delegate;
    private final int run;

    RunNamingLlmProvider(LlmProvider delegate, int run) {
        this.delegate = delegate;
        this.run = run;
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
                : new Completion(completion.text(), usage.withRun(run), completion.outputCapped());
    }
}
