package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.event.IntegrationEvent.FindingsMerged;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.AgentCallSlots;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.llm.ReviewKeyUse;
import dev.codespire.orchestrator.llm.ReviewSpend;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Answer;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Entry;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Held;
import dev.codespire.orchestrator.pipeline.AgentFanOut.MergeReady;
import dev.codespire.orchestrator.prompt.WorkerPromptTemplates;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import dev.codespire.orchestrator.review.agents.ReviewAgentSettings;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The orchestrator's half of separate agent runs on the API (review agents, increment 2, Decisions 3, 5 and 7). A plan
 * opens the review's fan-out row and sends one {@code GenerateAgentReview} per entry, each behind the spend gate; each
 * answer is charged under its own slot, outside the stale-run guard, and marks its entry; when every entry answered or
 * failed, a {@code MergeFindings} is sent, or the review fails when nothing finished or the pinned policy says so. Every
 * step runs under the review's round lock, so it never interleaves with the sweep or a Re-run.
 */
@ApplicationScoped
public class AgentResults {

    /** Why an entry still outstanding at its deadline failed. */
    static final String DEADLINE_FAILURE = "no answer before the deadline";

    /** How long a retryable failure waits before its second dispatch. */
    static final long RETRY_DELAY_SECONDS = 30;

    @Inject AgentFanOutStore fanOut;
    @Inject AgentCallStore calls;
    @Inject AgentRecovery recovery;
    @Inject AgentReviewEmitter agentCommands;
    @Inject CommandsEmitter commands;
    /** Fails a review whose agents did not finish; a CDI cycle with client proxies on both sides, as harness results are. */
    @Inject ResultSaga saga;
    @Inject ReviewLifecycleService lifecycle;
    @Inject ReviewProjection projection;
    @Inject LlmModelRegistry llmModels;
    @Inject ReviewAgentSettings agentSettings;
    @Inject WorkerLlmCredentials workerLlmCredentials;
    @Inject ReviewKeyUse keyUse;
    @Inject ReviewKeyFeedback keyFeedback;
    @Inject WorkerCredentials workerCredentials;
    @Inject SpendGate spendGate;
    @Inject WorkerPromptTemplates promptTemplates;
    @Inject ReviewRoundLock rounds;
    @Inject TimelineBroadcaster timeline;

    /** Every agent's deadline, and each command's {@code notAfter}; above one call's timeout and a queue's wait. */
    @ConfigProperty(name = "spire.review.agent-deadline-seconds", defaultValue = "3600")
    long deadlineSeconds;

    /** How long a worker holds an agent's claim: its LLM timeout plus 300 s (review of PR #502, H-1). Keep them in step. */
    @ConfigProperty(name = "spire.review.agent-claim-lease-seconds", defaultValue = "900")
    long claimLeaseSeconds;

    Clock clock = Clock.systemUTC();

    /** Which paid call a charge is for, and the key that paid when one is recorded. */
    private record Charge(String reviewId, String slot, ChargeKind kind, Optional<UUID> key) {
    }

    /** The credentials one dispatch carries, or why it may not be paid for. */
    private record Dispatch(String scmCredential, DefaultLlm llm, String refusal) {
    }

    /** The lead planned separate agents: charge its reconcile, then open the fan-out and send its entries. */
    public void planned(AgentsPlanned e) {
        if (e.reconcileUsage() != null) {
            // Outside the guard, as ReviewGenerated's charge is: the call was paid whatever happened since.
            String slot = CallRefs.reviewSlot(e.commit(), e.run());
            charge(new Charge(e.reviewId(), slot, ChargeKind.RECONCILE, keyUse.keyOf(e.reviewId(), slot)),
                    e.reconcileUsage());
        }
        rounds.holding(e.reviewId(), () -> {
            if (current(new FanOutKey(e.reviewId(), e.commit(), e.run()), "AgentsPlanned")) {
                open(e);
            }
            return true;
        });
    }

    private void open(AgentsPlanned e) {
        FanOutKey key = new FanOutKey(e.reviewId(), e.commit(), e.run());
        AgentFailurePolicy policy = projection.repositoryIdOf(e.reviewId())
                .map(id -> agentSettings.of(id).onFailure()).orElse(AgentFailurePolicy.DEFAULT);
        Instant now = Instant.now(clock);
        if (!fanOut.open(e, policy, now.plusSeconds(deadlineSeconds))) {
            // Open already (the sweep sends what is due) or closed once handed on: a redelivery opens nothing (PR #502).
            timeline.record("result", "dropped:AgentsPlanned", e.reviewId(), "this run's fan-out was opened before");
            return;
        }
        projection.appendEvent(e.reviewId(), "result", "AgentsPlanned", e.separate().size() + " separate agents"
                + (e.combined() ? " and the combined call" : ""));
        dispatchDue(key, now);
        tryMerge(key, now);
    }

    /** One agent answered or failed: charge its call, then mark its entry and merge when it was the last. */
    public void answered(AgentReviewGenerated e) {
        if (e.usage() != null) {
            charge(new Charge(e.reviewId(), AgentCallSlots.of(e.commit(), e.run(), e.agent()), ChargeKind.REVIEW,
                    keyThatPaid(e)), e.usage());
        }
        FanOutKey key = new FanOutKey(e.reviewId(), e.commit(), e.run());
        rounds.holding(e.reviewId(), () -> {
            if (current(key, "AgentReviewGenerated")) {
                calls.answer(key, new Answer(AgentFanOut.stored(e.agent()), e.attempt(),
                                AgentFailureReasons.reasonOf(e), e.retryable()),
                        Instant.now(clock).plusSeconds(RETRY_DELAY_SECONDS));
                tryMerge(key, Instant.now(clock));
            }
            return true;
        });
    }

    /** The key the agent's call was sent with; the round's for a call sent before each call's key was recorded. */
    private Optional<UUID> keyThatPaid(AgentReviewGenerated e) {
        return keyUse.keyOf(e.reviewId(), AgentCallSlots.sentWith(e.commit(), e.run(), e.agent()))
                .or(() -> keyUse.keyOf(e.reviewId(), CallRefs.reviewSlot(e.commit(), e.run())));
    }

    /**
     * The merged answer: verified once and posted (7c), or the review fails when nothing finished or the pinned policy
     * says so. Applied once, for the current run of an open fan-out; the row is closed only after the post was sent, so
     * a failure in between leaves it for a redelivery (the post is idempotent downstream).
     */
    public void merged(FindingsMerged e) {
        FanOutKey key = new FanOutKey(e.reviewId(), e.commit(), e.run());
        rounds.holding(e.reviewId(), () -> {
            Optional<Held> held = current(key, "FindingsMerged") ? fanOut.held(key) : Optional.empty();
            if (held.isEmpty()) {
                timeline.record("result", "dropped:FindingsMerged", e.reviewId(), "no open fan-out for this run");
                return false;
            }
            List<FailedAgent> failed = e.result().failedAgents();
            if (e.answered().isEmpty() || (!failed.isEmpty() && held.get().policy() == AgentFailurePolicy.FAIL_REVIEW)) {
                endings().end(key, failed);
            } else if (!saga.verifyThenPost(e.asGenerated())) {
                // Nothing was sent (no account): the row keeps the review, and the sweep sends the merge again later.
                timeline.record("result", "kept:FindingsMerged", e.reviewId(), "the post was not sent");
                return false;
            }
            fanOut.close(key);
            return true;
        });
    }

    /**
     * The sweep's pass over one fan-out at {@code now}, under the round lock: a run no longer current is closed; else
     * stored answers are recovered first (no gate), then silent entries fail, due retries go and the merge is sent.
     */
    void sweep(FanOutKey key, Instant now) {
        if (!current(key, "AgentFanOutSweep")) {
            fanOut.close(key);
            return;
        }
        AgentFanOut.Silence silence = new AgentFanOut.Silence(now, java.time.Duration.ofSeconds(claimLeaseSeconds));
        fanOut.held(key).ifPresent(held -> recovery.replayStored(held, silence));
        calls.failPastDeadline(key, silence, DEADLINE_FAILURE);
        dispatchDue(key, now);
        resendSilent(key, silence);
        tryMerge(key, now);
    }

    /**
     * Sends again, through the spend gate, every entry sent but never answered near (not past) the deadline: a stored
     * answer is replayed, charged under its own ref and applied once. Past the deadline {@link AgentRecovery} does it.
     */
    void resendSilent(FanOutKey key, AgentFanOut.Silence silence) {
        Optional<Held> held = fanOut.held(key);
        if (held.isEmpty()) {
            return;
        }
        for (Entry entry : calls.silent(key, silence)) {
            Dispatch dispatch = dispatchable(key);
            if (dispatch.refusal() == null) {
                send(held.get(), entry, dispatch);
                calls.markResent(key, entry.agent(), silence.now());
            }
        }
    }

    /** Sends every entry never sent, or due for its second dispatch; the caller holds the round lock. */
    void dispatchDue(FanOutKey key, Instant now) {
        Optional<Held> held = fanOut.held(key);
        if (held.isEmpty()) {
            return;
        }
        for (Entry entry : calls.undispatched(key, now)) {
            Dispatch dispatch = dispatchable(key);
            if (dispatch.refusal() != null) {
                calls.fail(key, entry.agent(), dispatch.refusal());
                continue;
            }
            send(held.get(), entry, dispatch);
            // Only after the send: a redelivered plan or the sweep never sends this entry again.
            calls.markDispatched(key, entry.agent(), now);
        }
    }

    /** The key is recorded before the send: the answer, and its charge, can arrive at once. */
    private void send(Held held, Entry entry, Dispatch dispatch) {
        FanOutKey key = held.key();
        keyUse.recordSent(key.reviewId(), AgentCallSlots.sentWith(key.commit(), key.run(), entry.agent()),
                dispatch.llm().keyId());
        agentCommands.emit(command(held, entry, dispatch));
    }

    /** The pre-spend checks every paid call passes, run before each dispatch (first and retry). */
    private Dispatch dispatchable(FanOutKey key) {
        // The round's slot, never the agent's: every agent of a round is paid with one key.
        DefaultLlm llm = workerLlmCredentials.resolveForReview(key.reviewId(),
                CallRefs.reviewSlot(key.commit(), key.run()));
        // Fixed reasons: the figures behind a refusal are on the dashboard's own notes, never on an agent's line.
        if (!llm.isSpendable()) {
            return new Dispatch(null, null, llm.isKeyRefusal() ? AgentFailureReasons.REFUSED_KEY
                    : AgentFailureReasons.REFUSED_MODEL);
        }
        if (spendGate.decide().refused()) {
            return new Dispatch(null, null, AgentFailureReasons.REFUSED_CAP);
        }
        return workerCredentials.packForReview(key.reviewId()).map(scm -> new Dispatch(scm, llm, null))
                .orElse(new Dispatch(null, null, AgentFailureReasons.REFUSED_ACCOUNT));
    }

    private GenerateAgentReview command(Held held, Entry entry, Dispatch dispatch) {
        FanOutKey key = held.key();
        RepoRef repo = ReviewIds.parse(key.reviewId()).repo();
        WorkerPromptTemplates.CommandPrompts prompts = promptTemplates.forReviewCommand(repo);
        return new GenerateAgentReview(key.reviewId(), repo, held.prId(), key.commit(), key.run(),
                AgentFanOut.wire(entry.agent()), entry.attempt(), held.contextRef(), held.agents(),
                projection.priorRunFor(key.reviewId()).orElse(null), held.verdicts(), prompts.review(),
                prompts.lensAdditions(), held.deadline(), dispatch.scmCredential(), dispatch.llm().packed(), false)
                .withReviewRound(saga.reviewRoundOf(key.reviewId()));
    }

    /**
     * When every entry settled: the review fails if nothing finished (an empty merge would read as a clean review) or
     * the pinned policy says to fail it; otherwise the merge is sent. The caller holds the round lock.
     */
    void tryMerge(FanOutKey key, Instant now) {
        Optional<MergeReady> ready = fanOut.claimMerge(key, now);
        if (ready.isEmpty()) {
            return;
        }
        MergeReady merge = ready.get();
        List<FailedAgent> failed = merge.failed().stream()
                .map(f -> new FailedAgent(f.agent().isEmpty() ? FailedAgent.COMBINED : f.agent(), f.reason())).toList();
        if (AgentFailureReasons.anyCallFailed(failed)) {
            // Also when others answered: a dead key fails every review it is picked for until it leaves the pool.
            keyFeedback.generateFailed(key.reviewId(), CallRefs.reviewSlot(key.commit(), key.run()));
        }
        if (merge.answered().isEmpty() || (!failed.isEmpty() && merge.held().policy() == AgentFailurePolicy.FAIL_REVIEW)) {
            endings().end(key, failed);
            fanOut.close(key);
            return;
        }
        Optional<String> scm = workerCredentials.packForReview(key.reviewId());
        if (scm.isEmpty()) {
            // The lease lapses and the sweep sends it again once the account is back.
            timeline.record("result", "skipped:MergeFindings", key.reviewId(), "no enabled SCM provider");
            return;
        }
        commands.emit(new MergeFindings(key.reviewId(), ReviewIds.parse(key.reviewId()).repo(), merge.held().prId(),
                key.commit(), key.run(), merge.answered(), failed, projection.priorRunFor(key.reviewId()).orElse(null),
                merge.held().verdicts(), scm.get()).withReviewRound(saga.reviewRoundOf(key.reviewId())));
    }

    /**
     * The review is still on this commit and run: ADR-013's guard, plus the run a Re-run on the same head moved on. The
     * run is the round of the history loaded here, never the ledger's count, which reads as run 1 on a read failure and
     * would close a live later run's fan-out for good (review of PR #502, mole; issue #503).
     */
    boolean current(FanOutKey key, String phase) {
        ReviewState state = lifecycle.currentState(key.reviewId());
        if (state.isReviewing() && Objects.equals(key.commit(), state.currentCommit())
                && key.run() == state.round()) {
            return true;
        }
        timeline.record("result", "dropped:" + phase, key.reviewId(), "stale run — superseded, re-run or cancelled");
        return false;
    }

    private AgentEndings endings() {
        return new AgentEndings(new AgentEndings.Sinks(saga, workerLlmCredentials));
    }

    private void charge(Charge request, ModelUsage usage) {
        String key = request.key().map(UUID::toString).orElse(null);
        projection.recordCharges(ChargeCall.forReview(new ReviewSpend(request.reviewId(),
                CallRefs.of(request.reviewId(), request.slot(), request.kind()), request.kind(), key), usage.model(),
                llmModels.priceCall(usage.model(), usage)));
    }
}
