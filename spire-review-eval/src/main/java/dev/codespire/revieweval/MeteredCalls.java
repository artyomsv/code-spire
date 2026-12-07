package dev.codespire.revieweval;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.worker.pipeline.ApiReplayPipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

/**
 * The replay's meter: it admits each batch of calls against the {@link SpendCap} with the catalog estimate, and records
 * every call's usage and cost. A call that failed may still have been billed (a timeout after the provider took the
 * request), so its estimate is counted as spent.
 */
final class MeteredCalls implements ApiReplayPipeline.Meter {

    /** The note on a call whose reported input passed an unpriced long-context tier ({@link PriceTiers}). */
    static final String UNPRICED_TIER = "unpriced long-context tier";

    /**
     * One paid call: its name, its usage (null when it failed), its cost (null when it cannot be priced) and why its
     * cost is missing, when the reason is known.
     */
    record CallRecord(String call, ModelUsage usage, Long costMillicents, boolean failed, String note) {

        /** A call the provider answered, priced from its reported usage. */
        static CallRecord answered(String call, ModelUsage usage, Long costMillicents) {
            return new CallRecord(call, usage, costMillicents, false, null);
        }

        /** A call that failed, charged at its estimate (null when it was never priced). */
        static CallRecord failed(String call, Long estimateMillicents) {
            return new CallRecord(call, null, estimateMillicents, true, null);
        }
    }

    private final SpendCap cap;
    private final ModelPrice price;
    private final List<CallRecord> calls = new ArrayList<>();

    MeteredCalls(SpendCap cap, ModelPrice price) {
        this.cap = cap;
        this.price = price;
    }

    @Override
    public void admit(List<Prompt> prompts, ModelParams params) {
        prompts.forEach(price::checkTier);
        cap.admit(price.estimate(prompts, outputCap(params)));
    }

    @Override
    public LlmProvider named(String call, LlmProvider provider) {
        return new Recording(call, provider);
    }

    /** The calls recorded since the last drain, for one head's row and file. */
    synchronized List<CallRecord> drain() {
        List<CallRecord> drained = List.copyOf(calls);
        calls.clear();
        return drained;
    }

    private synchronized void keep(CallRecord record) {
        calls.add(record);
        cap.record(record.costMillicents());
    }

    /** The output cap a call sends ({@code LangChain4jLlmProvider}: the params' max tokens, else the default). */
    static int outputCap(ModelParams params) {
        return params.maxTokens() != null ? params.maxTokens() : ModelParams.DEFAULT_MAX_OUTPUT_TOKENS;
    }

    /** A provider that records each completed or failed call under its name. */
    private final class Recording implements LlmProvider {

        private final String call;
        private final LlmProvider inner;

        Recording(String call, LlmProvider inner) {
            this.call = call;
            this.inner = inner;
        }

        @Override
        public String id() {
            return inner.id();
        }

        @Override
        public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
            Completion completion;
            try {
                completion = inner.complete(prompt, params).toCompletableFuture().join();
            } catch (RuntimeException e) {
                keep(CallRecord.failed(call, price.estimate(List.of(prompt), outputCap(params))));
                // The provider's own failure, as the worker's PaidCalls would see it without this wrapper.
                Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
                return CompletableFuture.failedFuture(cause);
            }
            ModelUsage usage = completion.usage();
            // Past an unpriced tier the cost is null, which stops every later call (SpendCap).
            keep(new CallRecord(call, usage, price.cost(usage), false, price.overTier(usage) ? UNPRICED_TIER : null));
            return CompletableFuture.completedFuture(completion);
        }
    }
}
