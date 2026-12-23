package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.InMemoryKeyUse;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.prompt.WorkerPromptTemplates;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.BeforeEach;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;

/**
 * {@link AgentResults} over hand-written fakes (review agents 2b): the fan-out in memory, the agent lane and cs.commands
 * captured, the review in REVIEWING on {@link HarnessSagaFakes#COMMIT}, and the saga's failure path recorded. Every
 * collaborator a fan-out reaches is a fake, because each real one opens a database (CLAUDE.md, saga fakes).
 */
abstract class AgentResultsFixture {

    /** The round the saga reports for the review; none unless a test sets it (round-aware re-review). */
    dev.codespire.contract.review.ReviewRound round;

    static final Instant NOW = Instant.parse("1970-01-02T00:00:00Z");

    final InMemoryAgentFanOut fanOut = new InMemoryAgentFanOut();
    final HarnessSagaProjection projection = new HarnessSagaProjection();
    final List<GenerateAgentReview> sent = new ArrayList<>();
    final List<ActionCommand> commands = new ArrayList<>();
    final List<ReviewFailed> failures = new ArrayList<>();
    /** Whether each failure may restart by itself, beside {@link #failures}. */
    final List<FailureOutlook> outlooks = new ArrayList<>();
    final List<RecordCommand> recorded = new ArrayList<>();
    final List<String> timelineLines = new ArrayList<>();
    AgentResults results;
    int run = 1;
    /** How many spend-gate decisions allow before the gate refuses; negative is never. */
    int allowedCalls = -1;
    /** Every spend-gate decision refuses while set: a cap reached and kept. */
    boolean spendRefused;
    RuntimeException sendFailure;
    /** The round's key each charge names; none unless a test records one. */
    final InMemoryKeyUse keyUse = new InMemoryKeyUse();
    /** The keys that failed agent calls had checked. */
    final RecordingKeyFeedback keyFeedback = new RecordingKeyFeedback();
    /** The key slot each dispatch resolved its credential under. */
    final List<String> keySlots = new ArrayList<>();
    /** What every dispatch may spend, or why it may not. */
    DefaultLlm llm = DefaultLlm.spendable("TEST-packed-llm", "TEST-model");

    @BeforeEach
    void wire() {
        results = new AgentResults();
        results.fanOut = fanOut;
        results.calls = fanOut.calls;
        results.projection = projection;
        results.commands = HarnessSagaFakes.commands(commands);
        results.timeline = HarnessSagaFakes.timeline(timelineLines);
        results.lifecycle = lifecycle();
        results.agentSettings = SagaRepositoryFakes.defaultAgentSettings();
        results.deadlineSeconds = 3600;
        results.claimLeaseSeconds = 900; // the worker's default: a 600 s timeout plus 300 s
        results.clock = Clock.fixed(NOW, ZoneOffset.UTC);
        results.agentCommands = new AgentReviewEmitter() {
            @Override
            public void emit(GenerateAgentReview command) {
                if (sendFailure != null) {
                    throw sendFailure;
                }
                sent.add(command);
            }
        };
        results.saga = recordingSaga();
        results.recovery = new AgentRecovery();
        results.recovery.calls = fanOut.calls;
        results.recovery.agentCommands = results.agentCommands;
        wireCalls();
    }

    /** What a dispatch reaches: a price, an LLM and an account, a spend gate, the prompts, the round lock. */
    private void wireCalls() {
        results.llmModels = new LlmModelRegistry() {
            @Override
            public List<ChargeLine> priceCall(String model, ModelUsage usage) {
                return List.of();
            }
        };
        results.keyUse = keyUse;
        keyFeedback.keyUse = keyUse;
        results.keyFeedback = keyFeedback;
        results.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                keySlots.add(keySlot);
                return llm;
            }
        };
        results.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed-scm");
            }
        };
        results.spendGate = new SpendGate() {
            @Override
            public Decision decide() {
                boolean refused = spendRefused || allowedCalls-- == 0;
                return refused ? Decision.of(CapRefusal.callCapReached(1, 1)) : Decision.of(CapRefusal.allow());
            }
        };
        results.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public PromptTemplate forKind(PromptKind kind, RepoRef repo) {
                return null;
            }
        };
        results.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
    }

    /** The review in REVIEWING on {@link HarnessSagaFakes#COMMIT}, its round the fixture's {@link #run}. */
    private ReviewLifecycleService lifecycle() {
        ReviewLifecycleService recording = HarnessSagaFakes.lifecycle(recorded);
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                return recording.handle(reviewId, command);
            }

            @Override
            public ReviewState currentState(String reviewId) {
                ReviewState state = recording.currentState(reviewId);
                return new ReviewState(state.reviewId(), state.repo(), state.prId(), state.status(),
                        state.currentCommit(), state.reviewedCommits(), state.summaryCommentId(), state.threads(),
                        state.raisedFindingComments(), run);
            }
        };
    }

    /** The saga's terminal failure, recorded instead of run: it projects and records through real collaborators. */
    private ResultSaga recordingSaga() {
        ResultSaga saga = new ResultSaga() {
            // Round-aware re-review: the command's round is read through the saga; this fake has no readers, so none.
            @Override
            public dev.codespire.contract.review.ReviewRound reviewRoundOf(String reviewId) {
                return round;
            }

            @Override
            void onReviewFailed(ReviewFailed e, FailureOutlook outlook) {
                failures.add(e);
                outlooks.add(outlook);
            }
        };
        // A refusal runs for real: what it writes to is recorded here.
        saga.projection = projection;
        saga.timeline = results.timeline;
        saga.lifecycle = results.lifecycle;
        return saga;
    }

    static AgentsPlanned planned(List<String> separate, boolean combined) {
        return new AgentsPlanned(REVIEW_ID, PR, COMMIT, 1, separate, combined, List.of(), null, "TEST-context",
                new ReviewAgents(1, ReviewDepth.THOROUGH, 4));
    }

    static AgentReviewGenerated answer(String agent, int attempt) {
        return new AgentReviewGenerated(REVIEW_ID, PR, COMMIT, 1, agent, attempt, 1, ModelUsage.of("TEST-model", 10, 5),
                null, false);
    }

    static AgentReviewGenerated failed(String agent, int attempt, boolean retryable) {
        // A worker from before the fixed categories put the exception text here: the orchestrator keeps none of it.
        return new AgentReviewGenerated(REVIEW_ID, PR, COMMIT, 1, agent, attempt, 0, null, "the call failed: TEST-SECRET",
                retryable);
    }

    static FanOutKey key() {
        return new FanOutKey(REVIEW_ID, COMMIT, 1);
    }

    void policy(AgentFailurePolicy policy) {
        results.agentSettings = SagaRepositoryFakes.agentSettings(ReviewDepth.THOROUGH, policy);
    }

    List<String> chargedRefs() {
        return projection.charges.stream().map(dev.codespire.orchestrator.llm.ChargeCall::callRef).toList();
    }

    List<ActionCommand.MergeFindings> merges() {
        return commands.stream().filter(ActionCommand.MergeFindings.class::isInstance)
                .map(ActionCommand.MergeFindings.class::cast).toList();
    }
}
