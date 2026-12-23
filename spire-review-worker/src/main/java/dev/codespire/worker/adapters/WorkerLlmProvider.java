package dev.codespire.worker.adapters;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.AnswerFollowUp;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.VerifyFindings;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.llm.DiffBudget;
import dev.codespire.llm.LangChain4jLlmProvider;
import dev.codespire.llm.LlmConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Builds the LLM client for a GenerateReview command from the brokered, encrypted
 * {@link LlmCredential} (ADR-018) — the LLM analog of {@link WorkerScmClients}.
 * {@code spire.llm.provider=stub} forces the canned stub (dev/test); otherwise the
 * credential's type selects the model. No LLM config comes from env any more.
 */
@ApplicationScoped
public class WorkerLlmProvider {

    private static final Logger LOG = Logger.getLogger(WorkerLlmProvider.class);

    /**
     * The provider, the per-call params (temperature/maxTokens) and the input limits resolved from the credential.
     * The limits size a review's diff; {@link DiffBudget.Limits#UNKNOWN} keeps today's fixed budgets.
     */
    public record LlmClient(LlmProvider provider, ModelParams params, DiffBudget.Limits limits) {

        public LlmClient {
            limits = limits == null ? DiffBudget.Limits.UNKNOWN : limits;
        }

        /** No input limits: the stub, and tests that do not size a diff. */
        public LlmClient(LlmProvider provider, ModelParams params) {
            this(provider, params, DiffBudget.Limits.UNKNOWN);
        }

        /** The same client, whose every answer names the review run its call was sent for. */
        LlmClient inRun(int run) {
            return new LlmClient(new RunNamingLlmProvider(provider, run), params, limits);
        }
    }

    @ConfigProperty(name = "spire.llm.provider", defaultValue = "registry")
    String mode; // "stub" forces the stub; any other value uses the brokered credential

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    @Inject
    LlmTimeoutBudget budget;

    private final LlmClient stub = new LlmClient(new StubLlmProvider(),
            new ModelParams("stub-model", 0.2, null));

    public LlmClient forCommand(GenerateReview command) {
        if ("stub".equals(mode)) {
            return stub;
        }
        LlmCredential cred = unpack(command.reviewId(), command.llmCredential());
        if (cred == null) {
            return stub; // no credential brokered — safe fallback (shouldn't happen in active mode)
        }
        return clientFor(cred, budget.timeout()).inRun(command.agents().run());
    }

    /**
     * The pool id of the key {@code command} was sent with, for a failure that has no usage to name it. Null when the
     * command names none or cannot be read: the failure is reported all the same.
     */
    public String payerOf(GenerateReview command) {
        try {
            LlmCredential cred = unpack(command.reviewId(), command.llmCredential());
            return cred == null ? null : cred.keyId();
        } catch (RuntimeException e) {
            LOG.warnf("The API key of a failed review call for %s could not be named (%s)", command.reviewId(),
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** The verify call (review quality increment 7c) runs on the review's own provider and model. */
    public LlmClient forCommand(VerifyFindings command) {
        if ("stub".equals(mode)) {
            return stub;
        }
        LlmCredential cred = unpack(command.reviewId(), command.llmCredential());
        if (cred == null) {
            return stub;
        }
        return clientFor(cred, budget.timeout()).inRun(command.run());
    }

    /** A separate review agent's call (review agents, increment 2) runs on the review's own provider and model. */
    public LlmClient forCommand(GenerateAgentReview command) {
        if ("stub".equals(mode)) {
            return stub;
        }
        LlmCredential cred = unpack(command.reviewId(), command.llmCredential());
        if (cred == null) {
            return stub;
        }
        return clientFor(cred, budget.timeout()).inRun(command.run());
    }

    /** A reply belongs to no run: its thread and comment identify its call. */
    public LlmClient forCommand(AnswerFollowUp command) {
        if ("stub".equals(mode)) {
            return stub;
        }
        LlmCredential cred = unpack(command.reviewId(), command.llmCredential());
        if (cred == null) {
            return stub;
        }
        return clientFor(cred, budget.timeout());
    }

    /**
     * Build the model from a decrypted credential (no network call — model init is lazy).
     *
     * <p>Wrapped in {@link CircuitBreakingLlmProvider} so a provider that is down stops being paid
     * for on every review. Both LLM paths (GenerateReview and AnswerFollowUp) build their client
     * here, so one wrap covers both; the breaker's state is per API host and shared across commands,
     * which is the only scope at which it sees enough failures to open.
     */
    /**
     * Deliberately has no timeout-less overload. One existed for the tests, and it was the same trap
     * as the four-arg {@code ReviewResult} constructor that silently absorbed a new component: a
     * future production call site would compile clean and quietly use the library default instead of
     * the operator's configured budget. That bug is invisible on any deployment still on the default,
     * because the two numbers coincide — it would surface only on the deployment that raised the
     * timeout, which is the deployment that raised it because it needed to. Tests name the value.
     *
     * @param timeout the deployment's request budget, which {@link LlmTimeoutBudget} has already
     *                validated against the Kafka ack threshold.
     */
    LlmClient clientFor(LlmCredential cred, Duration timeout) {
        LlmConfig config = new LlmConfig(cred.baseUrl(), cred.apiKey(), cred.model(),
                cred.temperature(), timeout);
        LlmProvider provider = switch (cred.type()) {
            case LangChain4jLlmProvider.OPENAI_COMPATIBLE_TYPE -> LangChain4jLlmProvider.openAiCompatible(config);
            case "anthropic" -> LangChain4jLlmProvider.anthropic(config);
            case "gemini" -> LangChain4jLlmProvider.gemini(config);
            default -> throw new IllegalStateException("Unsupported LLM provider type: " + cred.type());
        };
        LlmProvider guarded = new CircuitBreakingLlmProvider(provider,
                CircuitBreakingLlmProvider.hostFor(cred.baseUrl(), cred.type()), ProviderCircuits.shared());
        LlmProvider named = cred.keyId() == null ? guarded : new PayerNamingLlmProvider(guarded, cred.keyId());
        return new LlmClient(named,
                new ModelParams(cred.model(), cred.temperature(), cred.maxTokens(), cred.profile()),
                new DiffBudget.Limits(cred.maxInputTokens(), cred.diffTokenCap()));
    }

    // Package-private, not private, so a test can supply a credential without standing up Tink:
    // what needs proving is which TIMEOUT the two forCommand paths hand to clientFor, and that was
    // unreachable behind decryption.
    LlmCredential unpack(String reviewId, String llmCredential) {
        if (llmCredential == null || llmCredential.isBlank()) {
            return null;
        }
        String workspace = ReviewIds.parse(reviewId).repo().workspace();
        try {
            return mapper.readValue(
                    encryption.decryptString(llmCredential, LlmCredential.aad(workspace)), LlmCredential.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to unpack LLM credential for " + workspace, e);
        }
    }

    /** Canned response for dev/test — never a real review (obvious STUB markers). */
    static final class StubLlmProvider implements LlmProvider {
        @Override
        public String id() {
            return "stub";
        }

        @Override
        public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
            String canned = """
                    { "summary": "STUB summary: pipeline works end-to-end (not a real review).",
                      "findings": [
                        { "path": "src/Demo.java", "line": 2, "endLine": 2, "severity": "INFO",
                          "message": "STUB finding: phase 1 scaffolding output.", "suggestion": null }
                      ] }
                    """;
            return CompletableFuture.completedFuture(
                    new Completion(canned, ModelUsage.of("stub-model", 0, 0)));
        }
    }
}
