package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.InMemoryKeyUse;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.memory.PreferenceFilter;
import dev.codespire.orchestrator.prompt.WorkerPromptTemplates;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.AnsweringMarks;
import dev.codespire.orchestrator.readmodel.CurrentRunHeader;
import dev.codespire.orchestrator.readmodel.EarlierPostThreads;
import dev.codespire.orchestrator.readmodel.ReplyKey;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import dev.codespire.orchestrator.readmodel.SuppressionBatch;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.view.TimelineBroadcaster;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * The saga's collaborators for {@link ResultSagaHarnessReviewTest}, each overriding every method the ContextAssembled,
 * ReviewGenerated and refusal paths reach: an un-overridden concrete method opens a real connection from a unit test
 * (CLAUDE.md, saga test fakes). Those that record take the list they record into.
 */
final class HarnessSagaFakes {

    static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    static final long PR = 7L;
    static final String REVIEW_ID = ReviewIds.reviewId(REPO, PR);
    static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    /** Marks an ending {@link #endings} saw arrive through {@code finishAndBroadcast}. */
    static final String THROUGH_BROADCAST = " via finishAndBroadcast";

    static final PreferenceFilter NO_PREFERENCES = new PreferenceFilter() {
        @Override
        public Filtered apply(RepoRef repo, ReviewResult result) {
            return new Filtered(result, List.of());
        }
    };

    static final FindingProjection SILENT_FINDINGS = new FindingProjection() {
        @Override
        public void recordGenerated(String reviewId, int round, String commit, List<Finding> findings) {
        }

        @Override
        public void recordThreadRefs(String reviewId, List<CommentsPosted.PostedInline> posted) {
        }

        @Override
        public void recordVerdicts(String reviewId, int round, List<FindingVerdict> verdicts) {
        }

        @Override
        public void markSuppressed(String reviewId, int round, SuppressionBatch batch) {
        }
    };

    private HarnessSagaFakes() {
    }

    /** A review in REVIEWING on {@link #COMMIT}; every record command is kept and appends nothing. */
    static ReviewLifecycleService lifecycle(List<RecordCommand> recorded) {
        return lifecycle(recorded, () -> 0);
    }

    /** The same, in the round {@code round} answers at each read. */
    static ReviewLifecycleService lifecycle(List<RecordCommand> recorded, IntSupplier round) {
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                recorded.add(command);
                return List.of();
            }

            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, REPO, PR, ReviewState.Status.REVIEWING, COMMIT, Set.of(), null,
                        Map.of(), Set.of(), round.getAsInt());
            }
        };
    }

    /** The real check over {@code saga}'s lifecycle and timeline; its lock, a Postgres advisory lock, is only a call here. */
    static EarlierRunAnswers earlierRuns(ResultSaga saga) {
        return earlierRuns(saga, new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        });
    }

    static EarlierRunAnswers earlierRuns(ResultSaga saga, ReviewRoundLock lock) {
        EarlierRunAnswers answers = new EarlierRunAnswers();
        answers.rounds = lock;
        answers.lifecycle = saga.lifecycle;
        answers.timeline = saga.timeline;
        answers.earlierThreads = new EarlierPostThreads() {
            @Override
            public void attach(CommentsPosted posted, int currentRound) {
            }
        };
        answers.header = new CurrentRunHeader() {
            /** By the token that the saga's projection reports; the real one opens a database. */
            @Override
            public boolean isReplaced(String reviewId, String runToken) {
                return saga.projection.runTokenOf(reviewId).map(token -> !token.equals(runToken)).orElse(false);
            }
        };
        return answers;
    }

    static CommandsEmitter commands(List<ActionCommand> emitted) {
        return new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                emitted.add(command);
            }
        };
    }

    /** Keeps each timeline line's type, which is where a started run's id is named. */
    static TimelineBroadcaster timeline(List<String> types) {
        return new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
                types.add(type);
            }
        };
    }

    /**
     * The reply endings over {@code projection}, with a stand-in for the per-reply marks (they open a database): each
     * reply a result ends lands in {@code ended} as {@code reviewId:commentId}, with {@link #THROUGH_BROADCAST} when it
     * ended through {@code finishAndBroadcast}. That call's one broadcast is counted on the real class in
     * {@code ReplyEndingBroadcastsIT}; this stand-in broadcasts nothing.
     */
    static FollowUpEndings endings(ReviewProjection projection, List<String> ended) {
        FollowUpEndings endings = new FollowUpEndings();
        endings.projection = projection;
        endings.answering = new AnsweringMarks() {
            @Override
            public void finish(ReplyKey reply) {
                ended.add(reply.reviewId() + ":" + reply.commentId());
            }

            @Override
            public void finishAndBroadcast(ReplyKey reply) {
                ended.add(reply.reviewId() + ":" + reply.commentId() + THROUGH_BROADCAST);
            }

            @Override
            public void finish(ReplyKey reply, dev.codespire.orchestrator.readmodel.EventLine ending) {
                finish(reply);
                projection.appendEvent(ending);
            }
        };
        return endings;
    }

    static ReviewThreadView silentThreads() {
        return new ReviewThreadView() {
            @Override
            public void markFindingThread(String reviewId, ThreadRef thread, String path, int line) {
            }

            @Override
            public void markSummaryThread(String reviewId, ThreadRef thread) {
            }
        };
    }

    /** A repository whose reviewer may approve and is known, reviewed through a usable account. */
    static void wireRepository(ResultSaga saga) {
        saga.repositories = SagaRepositoryFakes.approvingRepository();
        saga.checksWaits = SagaRepositoryFakes.noUnfinishedChecks();
        saga.terminalFailures = SagaRepositoryFakes.terminalFailures(
                SagaRepositoryFakes.noRestarts(new java.util.ArrayList<>()));
        saga.repositoryAccounts = new RepositoryAccounts() {
            @Override
            public boolean reviewerIdentityKnown(UUID repositoryId) {
                return true;
            }
        };
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed-scm");
            }
        };
    }

    /** What the API path reaches before GenerateReview: an LLM to spend on, a spend cap that allows, a prompt. */
    static void wireCalls(ResultSaga saga) {
        saga.earlierRuns = earlierRuns(saga); // over the lifecycle and the timeline the test has set by now
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.spendable("TEST-packed-llm", "TEST-model");
            }
        };
        saga.spendGate = new SpendGate() {
            @Override
            public Decision decide() {
                return Decision.of(CapRefusal.allow());
            }
        };
        saga.promptTemplates = new WorkerPromptTemplates() {
            @Override
            public PromptTemplate forKind(PromptKind kind, RepoRef repo) {
                return null;
            }
        };
        wireCharges(saga);
        saga.verifyPending = new InMemoryVerifyPending();
        // Every GenerateReview reads the agent cap (review agents increment 2); the real one opens a database.
        saga.maxAgents = SagaRepositoryFakes.maxAgents(4);
        // And the repository's depth (V130); the real one opens a database too.
        saga.agentSettings = SagaRepositoryFakes.defaultAgentSettings();
    }

    /** What a charge reaches: a price, the round it is filed under and the key it names. */
    private static void wireCharges(ResultSaga saga) {
        saga.keyUse = new InMemoryKeyUse();
        saga.llmModels = new LlmModelRegistry() {
            @Override
            public List<ChargeLine> priceCall(String model, ModelUsage usage) {
                return List.of();
            }
        };
        saga.runs = new dev.codespire.orchestrator.llm.NoRoundRuns() {
            @Override
            public int currentRun(String reviewId) {
                return 1;
            }

            @Override
            public int roundOrUnknown(String reviewId) {
                return 1;
            }
        };
    }
}
