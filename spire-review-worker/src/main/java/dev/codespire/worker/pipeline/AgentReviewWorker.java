package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.llm.AgentPlan;
import dev.codespire.llm.FindingsParser;
import dev.codespire.llm.LlmConfig;
import dev.codespire.llm.ReviewPromptBuilder;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import dev.codespire.worker.adapters.WorkerScmClients;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * One separate review agent's paid call on the agent lane (review agents 2, Decisions 3, 4 and 6), once per attempt
 * under the agent's run-bound claim ({@link AgentClaims}). It recomputes the plan and refuses an agent it does not hold,
 * builds the prompt (shared part first), makes one call, tags a separate agent's findings in code before the caps run,
 * and stores the answer encrypted under the claim. A command queued too close to its {@code notAfter} makes no call.
 */
@ApplicationScoped
public class AgentReviewWorker {

    private static final Logger LOG = Logger.getLogger(AgentReviewWorker.class);

    /** The prefix of a separate agent's claim: {@code LLM:agent:<name>#<run>}; the infix keeps any agent name apart. */
    static final String AGENT_KEY_PREFIX = "LLM:agent:";
    /** The prefix of the combined group's claim: {@code LLM:combined#<run>}, run-bound as the verify claim is. */
    static final String COMBINED_KEY_PREFIX = "LLM:combined#";

    static final String EXPIRED = "expired before it started";
    static final String NOT_PLANNED = "not in this review's plan";
    static final String UNREADABLE = "its stored answer could not be read";
    /** A fixed category: the exception's text stays in this worker's log (review of PR #502). */
    static final String CALL_FAILED = "the call failed";

    @Inject
    WorkerScmClients scm;

    @Inject
    WorkerLlmProvider llm;

    @Inject
    CommentIdempotencyStore idempotency;

    @Inject
    ResultsEmitter results;

    @Inject
    PromptLog promptLog;

    @Inject
    AssembledContextReader contextReader;

    @Inject
    ObjectMapper mapper;

    /** The stored answer quotes findings, which may quote source: it is encrypted at rest (ADR-014). */
    @Inject
    EncryptionService encryption;

    /** One call's budget: a command that cannot finish its call before {@code notAfter} does not start it. */
    @ConfigProperty(name = "spire.llm.timeout-seconds", defaultValue = LlmConfig.DEFAULT_TIMEOUT_SECONDS)
    int timeoutSeconds;

    Clock clock = Clock.systemUTC();

    /** What a lease adds to the call's timeout: the PR, diff and context reads before it, and the store after. */
    static final long LEASE_MARGIN_SECONDS = 300;

    /** A failed answer: the reason the summary shows, the usage when the failure was paid for, and whether to retry. */
    private record Failure(String reason, ModelUsage usage, boolean retryable) {
    }

    /** What the call reads besides the command: the review input, the plan, and the model client. */
    private record Material(ReviewPromptBuilder.ReviewInput input, AgentPlan plan, WorkerLlmProvider.LlmClient client) {
    }

    static String agentKey(String agent, int run) {
        return AGENT_KEY_PREFIX + agent + "#" + run;
    }

    static String combinedKey(int run) {
        return COMBINED_KEY_PREFIX + run;
    }

    /** The claim of an entry: a separate agent's, or the combined group's for a null or blank name. */
    static String keyOf(String agent, int run) {
        return agent == null || agent.isBlank() ? combinedKey(run) : agentKey(agent, run);
    }

    public void generate(GenerateAgentReview command) {
        generate(command, () -> { });
    }

    /**
     * Claims the agent's slot under a lease, runs {@code claimed} (the lane acks there), then answers. A second delivery
     * during the call makes no call; a kept answer or failure is re-emitted; only the next attempt takes a failure over.
     */
    public void generate(GenerateAgentReview command, Runnable claimed) {
        if (command.replayOnly()) {
            claimed.run();
            replay(command);
            return;
        }
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(command.reviewId(), command.commit(),
                keyOf(command.agent(), command.run()));
        CommentIdempotencyStore.Leased claim = AgentClaims.claim(idempotency,
                new AgentClaims.Request(slot, lease(), command.attempt()));
        claimed.run();
        switch (claim) {
            case CommentIdempotencyStore.Leased.Posted posted -> announce(command, posted.postedRef());
            case CommentIdempotencyStore.Leased.Held held -> LOG.infof("GenerateAgentReview %s for %s is answered by"
                    + " another delivery; this one makes no call", label(command.agent()), command.reviewId());
            case CommentIdempotencyStore.Leased.Won won -> {
                try {
                    owned(command, slot.anchorKey());
                } finally {
                    // Unless an answer or a failure was kept, the slot is freed (an abandoned command said nothing).
                    idempotency.release(slot);
                }
            }
        }
    }

    /** A replay-only command (review of PR #502, H-1): announces what is kept for its attempt; never claims or calls. */
    private void replay(GenerateAgentReview command) {
        announce(command, idempotency.postedFor(command.reviewId(), command.commit())
                .get(keyOf(command.agent(), command.run())));
    }

    /** Announces the answer or this attempt's failure the claim keeps; nothing for none or another attempt's failure. */
    private void announce(GenerateAgentReview command, String payload) {
        AgentReviewGenerated kept = payload == null ? null : stored(command, payload);
        if (kept == null) {
            LOG.infof("%s for %s: nothing is kept for attempt %d", label(command.agent()), command.reviewId(),
                    command.attempt());
            return;
        }
        results.emit(kept);
    }

    /** How long a claim excludes another delivery: one call, plus the fetches and the store around it. */
    Duration lease() {
        return Duration.ofSeconds(timeoutSeconds + LEASE_MARGIN_SECONDS);
    }

    /** The owner's work: refuse an expired command, else answer, turning a failure into a failed answer. */
    private void owned(GenerateAgentReview command, String key) {
        if (command.notAfter() != null && Instant.now(clock).isAfter(command.notAfter().minusSeconds(timeoutSeconds))) {
            // No call: the orchestrator's deadline is about to pass for this entry anyway.
            results.emit(recorded(command, key, new Failure(EXPIRED, null, false)));
            return;
        }
        AgentReviewGenerated answered;
        try {
            answered = answer(command, key);
        } catch (RuntimeException e) {
            answered = failed(command, key, e);
        }
        // Outside the guard: a lost emit of a stored answer is replayed later (PR #502, H-1), never announced as a failure.
        if (answered != null) {
            results.emit(answered);
        }
    }

    /** A failure before an answer was stored, kept and announced; null for a commit force-pushed away (nothing to say). */
    private AgentReviewGenerated failed(GenerateAgentReview command, String key, RuntimeException e) {
        Throwable cause = WorkerFailures.unwrap(e);
        if (WorkerFailures.isCommitGone(cause)) {
            LOG.infof("Abandoning GenerateAgentReview for %s: diff 404, commit force-pushed away", command.reviewId());
            return null;
        }
        LOG.warnf(cause, "GenerateAgentReview %s failed for %s", label(command.agent()), command.reviewId());
        return recorded(command, key, new Failure(CALL_FAILED, null, WorkerFailures.isRetryable(cause)));
    }

    /** A failed outcome, kept on the attempt's claim before it is announced, so a copy of the command replays it. */
    private AgentReviewGenerated recorded(GenerateAgentReview command, String key, Failure failure) {
        AgentClaims.StoredFailure kept = new AgentClaims.StoredFailure(command.attempt(), failure.retryable(),
                failure.reason());
        idempotency.release(new CommentIdempotencyStore.Slot(command.reviewId(), command.commit(), key));
        return failure(command, failure);
    }

    /** Fetches what the call reads, refuses an agent the plan does not hold, then calls; null when abandoned. */
    private AgentReviewGenerated answer(GenerateAgentReview command, String key) {
        WorkerScmClients.Clients clients = scm.forCommand(command);
        PullRequest pr = clients.diff().fetchPullRequest(command.repo(), command.prId());
        if (!Commits.matches(pr.headCommit(), command.commit())) {
            LOG.infof("Abandoning GenerateAgentReview for %s: PR head moved past %s", command.reviewId(), command.commit());
            return null;
        }
        Diff diff = clients.diff().fetchDiff(command.repo(), command.prId(), command.commit());
        List<ContextItem> context = contextReader.load(command.contextRef(), command.agents().maxRepoAgents());
        AgentPlan plan = AgentPlan.forApi(command.agents().depth(), context);
        if (!plan.plans(command.agent())) {
            return recorded(command, key, new Failure(NOT_PLANNED, null, false));
        }
        ReviewPromptBuilder.ReviewInput input = new ReviewPromptBuilder.ReviewInput(pr, diff.files(), context,
                AgentCallPrompt.exclusions(command));
        return call(command, key, new Material(input, plan, llm.forCommand(command)));
    }

    /** The paid call, then the tag, the caps and the notes; the answer is stored, and its announcement returned. */
    private AgentReviewGenerated call(GenerateAgentReview command, String key, Material material) {
        WorkerLlmProvider.LlmClient client = material.client();
        ReviewPromptBuilder.Built built = AgentCallPrompt.of(command,
                new AgentCallPrompt.Basis(material.input(), material.plan(), client.limits()));
        // Only a separate agent marks its shared prefix: an Economy call never writes a cache it would not read.
        ModelParams params = command.agent() == null ? client.params() : client.params().withCacheSharedPrefix(true);
        Completion completion = PaidCalls.complete(promptLog.tap("review:" + label(command.agent()), client.provider()),
                params, new PaidCalls.Call(built.prompt(), built.size()));
        ReviewResult parsed = FindingsParser.parse(completion);
        ReviewResult result = ReviewClipping.forAgent(
                command.agent() == null ? parsed : ReviewClipping.tagged(parsed, command.agent()), built);
        // Persist-then-emit, as the review call does: the mark makes the paid call unrepeatable.
        idempotency.markPosted(command.reviewId(), command.commit(), key,
                write(result, aad(command.reviewId(), command.commit(), key)));
        return new AgentReviewGenerated(command.reviewId(), command.prId(), command.commit(), command.run(),
                command.agent(), command.attempt(), count(result), result.usage(), null, false);
    }

    /**
     * What the claim keeps, re-announced: this attempt's failure, or the answer (one that cannot be read is a failed
     * agent); null for another attempt's failure, which is not this command's to announce.
     */
    private AgentReviewGenerated stored(GenerateAgentReview command, String payload) {
        java.util.Optional<AgentClaims.StoredFailure> kept = AgentClaims.failureOf(payload);
        if (kept.isPresent()) {
            return kept.get().attempt() != command.attempt() ? null
                    : failure(command, new Failure(kept.get().reason(), null, kept.get().retryable()));
        }
        String key = keyOf(command.agent(), command.run());
        ReviewResult result = read(payload, aad(command.reviewId(), command.commit(), key));
        if (result == null) {
            return failure(command, new Failure(UNREADABLE, null, false));
        }
        LOG.infof("Re-emitting AgentReviewGenerated %s for %s from the stored answer", label(command.agent()),
                command.reviewId());
        return new AgentReviewGenerated(command.reviewId(), command.prId(), command.commit(), command.run(),
                command.agent(), command.attempt(), count(result), result.usage(), null, false);
    }

    private static AgentReviewGenerated failure(GenerateAgentReview command, Failure failure) {
        return new AgentReviewGenerated(command.reviewId(), command.prId(), command.commit(), command.run(),
                command.agent(), command.attempt(), 0, failure.usage(), failure.reason(), failure.retryable());
    }

    /** How many findings an answer holds; a degraded answer may hold none at all. */
    private static int count(ReviewResult result) {
        return result.findings() == null ? 0 : result.findings().size();
    }

    private static String label(String agent) {
        return agent == null ? "combined" : agent;
    }

    /** Bound to the review, the commit and the agent's slot, so a stored answer cannot be read under another. */
    static String aad(String reviewId, String commit, String key) {
        return reviewId + "|" + commit + "|" + key;
    }

    private String write(ReviewResult result, String aad) {
        try {
            return encryption.encryptString(mapper.writeValueAsString(result), aad);
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The stored answer, or null when there is none or it cannot be read; the merge reads it the same way. */
    ReviewResult read(String payload, String aad) {
        if (payload == null) {
            return null;
        }
        try {
            return mapper.readValue(encryption.decryptString(payload, aad), ReviewResult.class);
        } catch (JsonProcessingException | RuntimeException e) {
            LOG.warnf("The stored agent answer under %s could not be read", aad);
            return null;
        }
    }
}
