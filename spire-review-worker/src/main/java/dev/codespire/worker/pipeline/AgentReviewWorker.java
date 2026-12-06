package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.RepoAgent;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.llm.AgentPlan;
import dev.codespire.llm.AgentReviewPrompt;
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
import java.time.Instant;
import java.util.List;

/**
 * One separate review agent's paid call on the agent lane (review agents, increment 2, Decisions 3, 4 and 6). It claims
 * the agent's run-bound slot, so a redelivery re-emits the stored answer and an earlier run's command still queued after
 * a Re-run fills only its own run's slot. It recomputes the review's plan and refuses an agent the plan does not hold,
 * builds the agent's prompt (the shared part first, its own text last) and makes one call. A separate agent's findings
 * are tagged with its name in code before the caps run, so its severity cap reads a tag the model never wrote; the
 * combined group keeps the fail-closed cap. The answer is stored encrypted under the claim; only its count and usage
 * travel on the event. A command still queued too close to its {@code notAfter} makes no call.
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
    static final String CALL_FAILED = "the call failed: ";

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
     * Claims the agent's slot, then runs {@code claimed} (the lane acks its record there), then answers. A claim already
     * posted re-emits the stored answer without paying.
     */
    public void generate(GenerateAgentReview command, Runnable claimed) {
        String key = keyOf(command.agent(), command.run());
        CommentIdempotencyStore.Claim claim = idempotency.claim(command.reviewId(), command.commit(), key);
        claimed.run();
        if (claim instanceof CommentIdempotencyStore.Claim.AlreadyPosted already) {
            results.emit(stored(command, already.postedRef()));
            return;
        }
        if (command.notAfter() != null && Instant.now(clock).isAfter(command.notAfter().minusSeconds(timeoutSeconds))) {
            // Left NULL, so nothing is stored: the orchestrator's deadline is about to pass for this entry anyway.
            results.emit(failure(command, new Failure(EXPIRED, null, false)));
            return;
        }
        try {
            answer(command, key);
        } catch (RuntimeException e) {
            Throwable cause = WorkerFailures.unwrap(e);
            if (WorkerFailures.isCommitGone(cause)) {
                LOG.infof("Abandoning GenerateAgentReview for %s: diff 404, commit force-pushed away", command.reviewId());
                return;
            }
            LOG.warnf(cause, "GenerateAgentReview %s failed for %s", label(command.agent()), command.reviewId());
            results.emit(failure(command, new Failure(CALL_FAILED + cause.getMessage(), null,
                    WorkerFailures.isRetryable(cause))));
        }
    }

    /** Fetches what the call reads, refuses an agent the plan does not hold, then calls. */
    private void answer(GenerateAgentReview command, String key) {
        WorkerScmClients.Clients clients = scm.forCommand(command);
        PullRequest pr = clients.diff().fetchPullRequest(command.repo(), command.prId());
        if (!Commits.matches(pr.headCommit(), command.commit())) {
            LOG.infof("Abandoning GenerateAgentReview for %s: PR head moved past %s", command.reviewId(), command.commit());
            return;
        }
        Diff diff = clients.diff().fetchDiff(command.repo(), command.prId(), command.commit());
        List<ContextItem> context = contextReader.load(command.contextRef(), command.agents().maxRepoAgents());
        AgentPlan plan = AgentPlan.forApi(command.agents().depth(), context);
        if (!plan.plans(command.agent())) {
            results.emit(failure(command, new Failure(NOT_PLANNED, null, false)));
            return;
        }
        ReviewPromptBuilder.ReviewInput input = new ReviewPromptBuilder.ReviewInput(pr, diff.files(), context,
                exclusions(command));
        call(command, key, new Material(input, plan, llm.forCommand(command)));
    }

    /** The paid call, then the tag, the caps and the notes; the answer is stored before it is announced. */
    private void call(GenerateAgentReview command, String key, Material material) {
        WorkerLlmProvider.LlmClient client = material.client();
        ReviewPromptBuilder.Built built = prompt(command, material);
        // Only a separate agent marks its shared prefix: an Economy call never writes a cache it would not read.
        ModelParams params = command.agent() == null ? client.params() : client.params().withCacheSharedPrefix(true);
        Completion completion = PaidCalls.complete(promptLog.tap("review:" + label(command.agent()), client.provider()),
                params, new PaidCalls.Call(built.prompt(), built.size()));
        ReviewResult parsed = FindingsParser.parse(completion);
        ReviewResult result = ReviewClipping.forAgent(
                command.agent() == null ? parsed : tagged(parsed, command.agent()), built);
        // Persist-then-emit, as the review call does: the mark makes the paid call unrepeatable.
        idempotency.markPosted(command.reviewId(), command.commit(), key,
                write(result, aad(command.reviewId(), command.commit(), key)));
        results.emit(new AgentReviewGenerated(command.reviewId(), command.prId(), command.commit(), command.run(),
                command.agent(), command.attempt(), count(result), result.usage(), null, false));
    }

    private static ReviewPromptBuilder.Built prompt(GenerateAgentReview command, Material material) {
        ReviewPromptBuilder.Setup setup = new ReviewPromptBuilder.Setup(
                ReviewPromptBuilder.review(command.reviewPrompt(), command.lensAdditions()), material.client().limits());
        if (command.agent() == null) {
            return ReviewPromptBuilder.buildCombined(material.input(), material.plan(), setup);
        }
        return AgentReviewPrompt.build(material.input(), reviewer(command.agent(), material.input().context()), setup);
    }

    /** A built-in agent by name, or the repository agent of that name in the capped context the plan was made from. */
    static AgentReviewPrompt.Reviewer reviewer(String agent, List<ContextItem> context) {
        if (AgentPlan.BUILT_IN_ORDER.contains(agent)) {
            return AgentReviewPrompt.Reviewer.builtIn(agent);
        }
        for (ContextItem item : context) {
            if (ContextItem.AGENT.equals(item.kind())) {
                RepoAgent parsed = RepoAgent.parse(item.title(), item.body());
                if (parsed.malformed() == null && agent.equals(parsed.name())) {
                    return AgentReviewPrompt.Reviewer.repository(parsed);
                }
            }
        }
        throw new IllegalStateException("The plan holds agent " + agent + " but the context has no such agent");
    }

    /** Every finding of a separate run carries the agent's name, set here rather than read from the model's text. */
    static ReviewResult tagged(ReviewResult result, String agent) {
        if (result.findings() == null || result.findings().isEmpty()) {
            return result;
        }
        List<Finding> tagged = result.findings().stream().map(finding -> finding.withAgent(agent)).toList();
        return result.withFindings(tagged);
    }

    /** On a re-review: the prior findings, placed by the reconcile's verdicts, which the agent must not report again. */
    private static List<PriorFinding> exclusions(GenerateAgentReview command) {
        if (command.priorRun() == null || command.priorRun().findings().isEmpty()) {
            return List.of();
        }
        return ReconcileCall.exclusionsFrom(command.verdicts(), command.priorRun().findings());
    }

    /** The answer stored under the claim, re-announced; one that cannot be read is a failed agent. */
    private AgentReviewGenerated stored(GenerateAgentReview command, String payload) {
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
