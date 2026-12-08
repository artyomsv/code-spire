package dev.codespire.llm;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * Default LlmProvider implementation behind LangChain4j (ADR: LangChain4j is
 * the default impl of the port, swappable). Synchronous under the hood —
 * callers are @Blocking worker threads; the CompletionStage is the port's
 * contract, not a promise of internal async I/O.
 *
 * <p>One class serves every backend: the wrapped {@link ChatModel} varies
 * (OpenAI-compatible, Anthropic, Gemini) and so does {@code paramFactory} — how
 * a request's parameters are shaped. OpenAI uses the per-model {@link
 * ModelParamProfile} dialect ({@link #requestParameters}); the native Anthropic
 * and Gemini clients take the profile-free {@link #nativeParameters} (temperature
 * + output cap only), which is all their APIs need.
 */
public class LangChain4jLlmProvider implements LlmProvider {

    private static final Logger LOG = System.getLogger(LangChain4jLlmProvider.class.getName());

    /**
     * Output cap applied when the caller leaves {@link ModelParams#maxTokens()}
     * unset — the paid call must never run without a bound (cost control).
     *
     * <p>Was 4096, which a reasoning model exhausts before it answers: this cap bounds the model's
     * thinking AND its reply together, so on a 17k-input-token diff two different models each
     * emitted exactly 4096 tokens and produced no parseable review at all, were charged for it, and
     * reported the run as clean. A small diff used 2106 by comparison, so the headroom here is what
     * a large one actually needs rather than a guess. Still a hard bound, and still only the
     * fallback: an operator who wants a different one sets max_tokens on their LLM provider.
     *
     * <p>The value lives in {@link ModelParams#DEFAULT_MAX_OUTPUT_TOKENS}: the orchestrator reserves the same
     * number out of the model's context window when it sizes a review's input.
     */
    private static final int DEFAULT_MAX_OUTPUT_TOKENS = ModelParams.DEFAULT_MAX_OUTPUT_TOKENS;

    /**
     * Retries LangChain4j makes inside one {@code chat} call: none. Its default is 2, and its retry loop treats a
     * timeout, a rate limit and a 5xx alike, so one call could send the whole prompt three times (and be billed for
     * each) before the caller saw a failure, and three timeouts took longer than the Kafka ack budget allows. The
     * application retries instead, where it knows the prompt's size: the review worker reports a transient failure
     * as retryable and the orchestrator's retry budget re-runs the review, except a large prompt's timeout; a reply
     * retries in the worker. {@code LlmTimeoutBudget} counts one attempt per call from this value.
     */
    public static final int SDK_MAX_RETRIES = 0;

    /** The ids the factories give; the id says which API dialect the model speaks. */
    static final String ANTHROPIC_ID_PREFIX = "anthropic/";
    static final String GEMINI_ID_PREFIX = "gemini/";

    /** The provider type ({@code LlmCredential.type}) built by {@link #openAiCompatible}. */
    public static final String OPENAI_COMPATIBLE_TYPE = "openai";

    /** The {@code UserMessage} attribute LangChain4j's Anthropic mapper reads as a prompt-cache breakpoint. */
    static final String CACHE_CONTROL = "cache_control";
    static final String EPHEMERAL = "ephemeral";

    private final ChatModel model;
    private final String id;
    private final Function<ModelParams, ChatRequestParameters> paramFactory;

    /** Defaults to the OpenAI dialect — the historical behavior + the {@link #openAiCompatible} path. */
    public LangChain4jLlmProvider(ChatModel model, String id) {
        this(model, id, LangChain4jLlmProvider::requestParameters);
    }

    public LangChain4jLlmProvider(ChatModel model, String id,
                                  Function<ModelParams, ChatRequestParameters> paramFactory) {
        this.model = model;
        this.id = id;
        this.paramFactory = paramFactory;
    }

    /** Builds the provider for any OpenAI-compatible endpoint from explicit config. */
    public static LangChain4jLlmProvider openAiCompatible(LlmConfig config) {
        // Temperature/max-tokens are applied per-request from the model's parameter
        // profile, NOT baked into the model here — otherwise a baked-in temperature
        // would leak onto reasoning models that reject it (it survives the merge).
        ChatModel chatModel = OpenAiChatModel.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .modelName(config.model())
                .timeout(config.timeout()) // ADR-013 LLM budget, operator-tunable
                .maxRetries(SDK_MAX_RETRIES)
                .build();
        return new LangChain4jLlmProvider(chatModel, "openai-compatible/" + config.model());
    }

    /** Builds the provider for Anthropic's native API from explicit config. */
    public static LangChain4jLlmProvider anthropic(LlmConfig config) {
        // Anthropic requires max_tokens on every request; nativeParameters always sends
        // one (the operator's cap or DEFAULT_MAX_OUTPUT_TOKENS), and a build-time default
        // is set too so the paid call is bounded even if a request slips through unset.
        ChatModel chatModel = AnthropicChatModel.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .modelName(config.model())
                .maxTokens(DEFAULT_MAX_OUTPUT_TOKENS)
                .timeout(config.timeout()) // ADR-013 LLM budget, operator-tunable
                .maxRetries(SDK_MAX_RETRIES)
                .build();
        return new LangChain4jLlmProvider(chatModel, ANTHROPIC_ID_PREFIX + config.model(),
                LangChain4jLlmProvider::nativeParameters);
    }

    /** Builds the provider for Google's native Gemini API from explicit config. */
    public static LangChain4jLlmProvider gemini(LlmConfig config) {
        ChatModel chatModel = GoogleAiGeminiChatModel.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .modelName(config.model())
                .timeout(config.timeout()) // ADR-013 LLM budget, operator-tunable
                .maxRetries(SDK_MAX_RETRIES)
                .build();
        return new LangChain4jLlmProvider(chatModel, GEMINI_ID_PREFIX + config.model(),
                LangChain4jLlmProvider::nativeParameters);
    }

    /**
     * Whether a request of this provider type carries {@link ModelParamProfile#reasoningEffort}: only the
     * OpenAI-compatible one ({@link #requestParameters}). The native Anthropic and Gemini clients take
     * {@link #nativeParameters}, which leaves it out, a catalog value included.
     */
    public static boolean sendsReasoningEffort(String providerType) {
        return OPENAI_COMPATIBLE_TYPE.equals(providerType);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
        try {
            return CompletableFuture.completedFuture(callModel(prompt, params));
        } catch (RuntimeException e) {
            // Resilience: some models (newer Claude, OpenAI reasoning models) reject a
            // non-default temperature outright. If the catalog wrongly flagged the model
            // as supporting it, recover by retrying once WITHOUT temperature rather than
            // failing the whole review — no tokens are billed on an invalid-request reject.
            if (params.profile().supportsTemperature() && rejectsTemperature(e)) {
                LOG.log(Level.WARNING, "Model " + params.model() + " rejected 'temperature' — retrying "
                        + "without it. Set the model's supportsTemperature=false in the catalog to avoid this round-trip.");
                try {
                    return CompletableFuture.completedFuture(callModel(prompt, withoutTemperature(params)));
                } catch (RuntimeException retryFailed) {
                    return CompletableFuture.failedFuture(retryFailed);
                }
            }
            return CompletableFuture.failedFuture(e);
        }
    }

    private Completion callModel(Prompt prompt, ModelParams params) {
        ChatRequest request = ChatRequest.builder()
                .messages(messages(prompt, params))
                .parameters(paramFactory.apply(params))
                .build();
        ChatResponse response = model.chat(request);
        // FinishReason.LENGTH is the provider saying it stopped at max_tokens. Carried rather than
        // inferred: a response cut off after some complete findings still parses, so without this the
        // review reports a partial finding set and looks finished.
        return new Completion(
                response.aiMessage().text(),
                TokenUsageMapper.map(params.model(), response.tokenUsage()),
                response.finishReason() == FinishReason.LENGTH);
    }

    /**
     * The system message and the user message, as every call sends them; a separate review agent's tail goes last as a
     * second user message, so the system and first user message stay a shared prefix (review agents, increment 2).
     * Gemini gets the tail appended to its one user message.
     */
    List<ChatMessage> messages(Prompt prompt, ModelParams params) {
        SystemMessage system = SystemMessage.from(prompt.system());
        if (prompt.tail() == null) {
            return List.of(system, sharedUser(prompt.user(), params));
        }
        if (id.startsWith(GEMINI_ID_PREFIX)) {
            return List.of(system, UserMessage.from(prompt.user() + "\n\n" + prompt.tail()));
        }
        return List.of(system, sharedUser(prompt.user(), params), UserMessage.from(prompt.tail()));
    }

    /**
     * The first user message. Marked for Anthropic's prompt cache only when the call asks for it: its one breakpoint
     * caches the system message and this message, which every separate agent of a review sends alike. An Economy
     * call never asks, since a cache write costs more than plain input and nothing would read it.
     */
    private UserMessage sharedUser(String user, ModelParams params) {
        if (!params.cacheSharedPrefix() || !id.startsWith(ANTHROPIC_ID_PREFIX)) {
            return UserMessage.from(user);
        }
        return UserMessage.builder().addContent(TextContent.from(user))
                .attributes(Map.of(CACHE_CONTROL, EPHEMERAL)).build();
    }

    /** The same params with temperature suppressed (profile.supportsTemperature = false). */
    private static ModelParams withoutTemperature(ModelParams params) {
        ModelParamProfile p = params.profile();
        return new ModelParams(params.model(), params.temperature(), params.maxTokens(),
                new ModelParamProfile(p.outputTokenParam(), false, p.reasoningEffort(), p.extraParams()),
                params.cacheSharedPrefix());
    }

    /** True when the failure was the provider rejecting the request because {@code temperature} was sent. */
    private static boolean rejectsTemperature(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains("temperature")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Build the OpenAI request parameters from the model's parameter profile — no
     * dialect is hardcoded. The output cap goes on {@code max_tokens} or
     * {@code max_completion_tokens} per the profile (or neither), temperature is
     * omitted for models that only accept the default, and {@code reasoning_effort}
     * / any operator-supplied extra params are passed through.
     *
     * <p>Passed to {@code model.chat(...)} via the request parameters: the real
     * {@link OpenAiChatModel} keeps its defaults as {@link OpenAiChatRequestParameters}
     * so the merge preserves these OpenAI-specific fields on the wire. (A bare mock
     * {@code ChatModel} would merge through the base interface and drop them — which
     * is why this method is unit-tested directly, not through a mock's merge.)
     * Package-private for that direct test.
     */
    static OpenAiChatRequestParameters requestParameters(ModelParams params) {
        ModelParamProfile profile = params.profile();
        OpenAiChatRequestParameters.Builder b = OpenAiChatRequestParameters.builder();

        if (profile.supportsTemperature()) {
            b.temperature(params.temperature());
        }
        // The paid call carries a hard output cap (cost control) unless the model rejects one.
        Integer cap = params.maxTokens() != null ? params.maxTokens() : DEFAULT_MAX_OUTPUT_TOKENS;
        switch (profile.outputTokenParam()) {
            case MAX_TOKENS -> b.maxOutputTokens(cap);
            case MAX_COMPLETION_TOKENS -> b.maxCompletionTokens(cap);
            case NONE -> { /* model rejects an explicit output cap */ }
        }
        if (profile.reasoningEffort() != null) {
            b.reasoningEffort(profile.reasoningEffort());
        }
        if (!profile.extraParams().isEmpty()) {
            b.customParameters(profile.extraParams());
        }
        return b.build();
    }

    /**
     * Request parameters for the native Anthropic/Gemini clients: a hard output cap
     * plus temperature — the only knobs those APIs need here. The OpenAI-specific
     * {@link ModelParamProfile} dialect (max_completion_tokens, reasoning_effort,
     * custom params) does not apply and is ignored, but {@code supportsTemperature}
     * DOES: newer Claude models (e.g. Fable) deprecate {@code temperature} and reject
     * the request outright when it is sent, so it is omitted when the profile says so.
     * Package-private for direct unit testing.
     */
    static ChatRequestParameters nativeParameters(ModelParams params) {
        // The paid call always carries a bound (cost control) — the operator's cap or the default.
        int cap = params.maxTokens() != null ? params.maxTokens() : DEFAULT_MAX_OUTPUT_TOKENS;
        var b = ChatRequestParameters.builder().maxOutputTokens(cap);
        if (params.profile().supportsTemperature()) {
            b.temperature(params.temperature());
        }
        return b.build();
    }
}
