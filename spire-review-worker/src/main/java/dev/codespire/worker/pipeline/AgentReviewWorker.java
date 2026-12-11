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
import dev.codespire.contract.review.ReviewRound;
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
    private record Material(ReviewPromptBuilder.ReviewInput input, AgentPlan plan, WorkerLlmProvider.LlmClient client,
                            String roundText) {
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

    /**
     * Claims the agent's slot for this attempt under a lease, then answers; the lane acknowledges the record only when
     * this returns. A second delivery during the call makes no call; this attempt's kept answer or failure is re-emitted;
     * an older attempt does nothing; only the next attempt takes a kept failure over (review of PR #502).
     */
    public void generate(GenerateAgentReview command) {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(command.reviewId(), command.commit(),
                keyOf(command.agent(), command.run()));
        if (command.replayOnly()) {
            // Review of PR #502, H-1: announces what is kept for its attempt; never claims or calls.
            announce(command, idempotency.outcome(slot, command.attempt()));
            return;
        }
        switch (idempotency.claimLeased(slot, lease(), command.attempt())) {
            case CommentIdempotencyStore.Leased.Posted posted -> announce(command, posted.postedRef());
            // Its owner died mid-call and the provider may have accepted that request: settled, never a second call.
            case CommentIdempotencyStore.Leased.Lapsed lapsed -> announce(command, lapsed.postedRef());
            case CommentIdempotencyStore.Leased.Held held -> LOG.infof("GenerateAgentReview %s for %s is answered by"
                    + " another delivery; this one makes no call", label(command.agent()), command.reviewId());
            case CommentIdempotencyStore.Leased.Won won -> ownedThenRelease(command, slot);
        }
    }

    /**
     * The owner's work, then the slot freed unless an outcome was kept (an abandoned command said nothing). An outcome
     * the store could not keep leaves the claim this attempt's and the record is nacked (issue #503): never paid again.
     */
    private void ownedThenRelease(GenerateAgentReview command, CommentIdempotencyStore.Slot slot) {
        try {
            owned(command, slot.anchorKey());
        } catch (AgentOutcomes.NotKept e) {
            throw e;
        } catch (RuntimeException | Error e) {
            idempotency.release(slot, command.attempt());
            throw e;
        }
        idempotency.release(slot, command.attempt());
    }

    /** Announces the answer or the failure the claim keeps for this attempt; nothing when it keeps none. */
    private void announce(GenerateAgentReview command, String payload) {
        if (payload == null) {
            LOG.infof("%s for %s: nothing is kept for attempt %d", label(command.agent()), command.reviewId(),
                    command.attempt());
        }
        announced(payload == null ? null : stored(command, payload));
    }

    /** How long a claim excludes another delivery: one call, plus the fetches and the store around it. */
    Duration lease() {
        return Duration.ofSeconds(timeoutSeconds + LEASE_MARGIN_SECONDS);
    }

    /** The owner's work: no call when the entry's deadline is about to pass, else answer; a failure is kept as such. */
    private void owned(GenerateAgentReview command, String key) {
        if (command.notAfter() != null && Instant.now(clock).isAfter(command.notAfter().minusSeconds(timeoutSeconds))) {
            announced(recorded(command, key, new Failure(EXPIRED, null, false)));
            return;
        }
        AgentReviewGenerated answered;
        try {
            answered = answer(command, key);
        } catch (AgentOutcomes.NotKept e) {
            throw e; // a paid answer the store could not keep is not a failed call (review of PR #502, mole)
        } catch (RuntimeException e) {
            answered = failed(command, key, e);
        }
        announced(answered);
    }

    /** Emits a kept outcome outside the call's guard (a lost emit is replayed, PR #502 H-1); null announces nothing. */
    private void announced(AgentReviewGenerated answered) {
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

    /** A failed outcome, kept on the attempt's own claim before it is announced (a copy replays it); else null. */
    private AgentReviewGenerated recorded(GenerateAgentReview command, String key, Failure failure) {
        AgentClaims.StoredFailure kept = new AgentClaims.StoredFailure(command.attempt(), failure.retryable(),
                failure.reason());
        return new AgentOutcomes(idempotency).keep(command, key, AgentClaims.encode(kept)) ? failure(command, failure)
                : null;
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
        InterHeadDiff interHead = new ReviewBase(idempotency, clients.diff(), command.reviewId(), command.repo(),
                pr.targetBranch()).limit(interHead(clients, command, diff));
        ReviewDelta delta = AgentCallPrompt.forAgent(command, ReviewDelta.of(interHead,
                command.reviewRound(), command.priorRun(), diff.files()), diff.files(), context);
        ReviewPromptBuilder.ReviewInput input = new ReviewPromptBuilder.ReviewInput(pr, delta.patches(), context,
                AgentCallPrompt.exclusions(command));
        return call(command, key, new Material(input, plan, llm.forCommand(command), delta.roundText()));
    }

    /**
     * The change since the last reviewed head, limited to the pull request's files (round-aware re-review, slice 2).
     * Read only from round 2; each agent reads its own, so a fault on one gives that agent the whole change.
     */
    private static InterHeadDiff interHead(WorkerScmClients.Clients clients, GenerateAgentReview command, Diff diff) {
        if (command.reviewRound() == null || command.reviewRound().mode() == ReviewRound.Mode.FULL
                || command.priorRun() == null) {
            return new InterHeadDiff.NotBounded();
        }
        InterHeadDiff fetched = InterHeadDiff.fetch(clients.diff(),
                new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit()),
                command.priorRun().headCommit());
        return InterHeadDiff.withinPullRequest(fetched, diff, command.commit());
    }

    /** The paid call, then the tag, the caps and the notes; the answer is stored, and its announcement returned. */
    private AgentReviewGenerated call(GenerateAgentReview command, String key, Material material) {
        WorkerLlmProvider.LlmClient client = material.client();
        ReviewPromptBuilder.Built built = AgentCallPrompt.of(command,
                new AgentCallPrompt.Basis(material.input(), material.plan(), client.limits(), material.roundText()));
        // Only a separate agent marks its shared prefix: an Economy call never writes a cache it would not read.
        ModelParams params = command.agent() == null ? client.params() : client.params().withCacheSharedPrefix(true);
        Completion completion = PaidCalls.complete(promptLog.tap("review:" + label(command.agent()), client.provider()),
                params, new PaidCalls.Call(built.prompt(), built.size()));
        ReviewResult parsed = FindingsParser.parse(completion);
        ReviewResult result = ReviewClipping.forAgent(
                command.agent() == null ? parsed : ReviewClipping.tagged(parsed, command.agent()), built);
        // Persist-then-emit, only on this attempt's own claim: a claim settled meanwhile keeps its outcome (H-4).
        if (!new AgentOutcomes(idempotency).keep(command, key, write(result, aad(command.reviewId(), command.commit(),
                key)))) {
            return null;
        }
        return new AgentReviewGenerated(command.reviewId(), command.prId(), command.commit(), command.run(),
                command.agent(), command.attempt(), count(result), result.usage(), null, false);
    }

    /** What the claim keeps for this attempt, re-announced: its failure, or its answer (unreadable is a failed agent). */
    private AgentReviewGenerated stored(GenerateAgentReview command, String payload) {
        java.util.Optional<AgentClaims.StoredFailure> kept = AgentClaims.failureOf(payload);
        if (kept.isPresent()) {
            return failure(command, new Failure(kept.get().reason(), null, kept.get().retryable()));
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

    String write(ReviewResult result, String aad) {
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
