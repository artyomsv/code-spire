package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.LlmModelRegistry;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.view.TimelineBroadcaster;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The fixture for the verdict tests: a ResultSaga wired with hand-written fakes (ADR-047 §4).
 *
 * <p>Collaborators are field-injected, so hand-written fakes are set directly — no CDI container, no
 * mocking framework. Every method the ReviewGenerated path reaches is overridden on purpose: these are
 * plain unit tests with no datasource, and an un-overridden concrete method opens a real connection.
 */
class ResultSagaVerdictFixture {

    static final RepoRef REPO = new RepoRef("acme", "web");
    static final String REVIEW_ID = ReviewIds.reviewId(REPO, 412L);
    static final String COMMIT = "cafe123";
    private static final int FIRST_RUN = 1;

    final List<ActionCommand> emitted = new ArrayList<>();
    final List<String> timelineLines = new ArrayList<>();
    final List<String> recordedVerdicts = new ArrayList<>();
    /** Each label outcome the saga recorded, as {@code commit:reason}; a null reason is a clear. */
    final List<String> recordedLabelFailures = new ArrayList<>();
    int openBlockers;
    /** A review whose only open finding is a MAJOR: blocking at MAJOR and MINOR, not at BLOCKER. */
    boolean majorOnly;
    /** A review whose only open finding is a MINOR: blocking at MINOR only (round-aware re-review). */
    boolean minorOnly;
    /** A level whose open-finding count cannot be read (review of PR #531); none by default. */
    BlockApprovalAt unreadableAt;
    /** The reviews already posted, as the runs fake reports them; unknown by default (today's rule). */
    java.util.OptionalInt posted = java.util.OptionalInt.empty();
    /** The repository's severity ladder: Major from round 3, no Blocker threshold, documents count unless a test says so. */
    Optional<dev.codespire.orchestrator.repository.SeverityLadder> ladder =
            Optional.of(new dev.codespire.orchestrator.repository.SeverityLadder(3, 0, true));
    /** The one open finding is a Major in a document: it counts only where documents do. */
    boolean documentMajorOnly;
    Optional<BlockApprovalAt> level = Optional.of(BlockApprovalAt.BLOCKER);
    Optional<Boolean> setting = Optional.of(true);
    Optional<Boolean> labels = Optional.of(false);
    boolean identityKnown = true;
    /** The commit whose review started on the check timeout (V121); none by default. */
    String unfinishedChecksOn = "TEST-no-such-commit";
    /** Why the held run's last check read failed; null when it answered. */
    String checksReadFailure;
    /** The run being posted; a hold names run 1. */
    int round = FIRST_RUN;
    /** The prior run the projection reports (round-aware re-review, slice 3: its declined findings). */
    PriorRun prior = new PriorRun(COMMIT, "sum-prior-1", List.of());
    /** Whether the header still names the round before the review's current one. */
    boolean headerBehind;
    /** Each command the aggregate was asked to decide. */
    final List<RecordCommand> handledCommands = new ArrayList<>();

    static ReviewGenerated generated() {
        return new ReviewGenerated(REVIEW_ID, 412L, COMMIT, new ReviewResult(List.of(), "s", ModelUsage.of(null, 0, 0)));
    }


    /** Minimal ResultSaga wired for ReviewGenerated -> PostComments and CommentsPosted. */
    ResultSaga saga() {
        ResultSaga saga = new ResultSaga();
        saga.findings = SILENT_FINDINGS;
        saga.preferenceFilter = NO_PREFERENCES;
        saga.lifecycle = new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                handledCommands.add(command);
                return List.of();
            }

            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, REPO, 412L, ReviewState.Status.REVIEWING,
                        COMMIT, java.util.Set.of(), null, java.util.Map.of(), java.util.Set.of());
            }
        };
        saga.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                emitted.add(command);
            }
        };
        saga.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
            }
        };
        saga.threads = new ReviewThreadView() {
            @Override
            public void markFindingThread(String reviewId, ThreadRef thread, String path, int line) {
            }

            @Override
            public void markSummaryThread(String reviewId, ThreadRef thread) {
            }
        };
        saga.projection = new dev.codespire.orchestrator.TestRepositoryProjection() {
            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
                timelineLines.add(type + " " + detail);
            }

            @Override
            public void appendEvent(dev.codespire.orchestrator.readmodel.EventLine line) {
            }

            @Override
            public void updateStage(String reviewId, int stage) {
            }

            @Override
            public void recordOutcome(String reviewId, ReviewResult result, int stage) {
            }

            @Override
            public void setNote(String reviewId, String note) {
            }

            @Override
            public Optional<PriorRun> priorRunFor(String reviewId) {
                return Optional.of(prior);
            }

            @Override
            public boolean headerIsBehind(String reviewId) {
                return headerBehind;
            }

            @Override
            public Optional<String> runTokenOf(String reviewId) {
                return Optional.of("TEST-run-7");
            }

            @Override
            public void recordReconciliation(String reviewId,
                    List<dev.codespire.contract.review.FindingVerdict> verdicts,
                    List<dev.codespire.contract.review.PriorFinding> priorFindings) {
            }

            @Override
            public void recordOpenFindings(String reviewId, ReviewResult result,
                    List<dev.codespire.contract.review.FindingVerdict> verdicts,
                    List<dev.codespire.contract.review.PriorFinding> priorFindings) {
            }

            @Override
            public void touch(String reviewId) {
            }

            @Override
            public void recordCharges(ChargeCall call) {
            }

            @Override
            public void recordPosted(String reviewId, String commit, String summaryCommentId, String runToken) {
            }

            // The three the decision and the posted-verdict write reach; the real ones open a database.
            @Override
            public int openBlocking(String reviewId, dev.codespire.orchestrator.repository.BlockingRule rule) {
                BlockApprovalAt at = rule.level();
                if (documentMajorOnly) {
                    return rule.blocks("docs/TEST-runbook.md", dev.codespire.contract.review.Severity.MAJOR) ? 1 : 0;
                }
                if (majorOnly) {
                    return at == BlockApprovalAt.BLOCKER ? 0 : 1;
                }
                if (at == unreadableAt) {
                    throw new IllegalStateException("TEST statement timeout");
                }
                if (minorOnly) {
                    return at == BlockApprovalAt.MINOR ? 1 : 0;
                }
                return openBlockers;
            }

            @Override
            public void recordPostedVerdict(String reviewId, String commit, ReviewVerdict verdict, String reviewRef, String reviewUrl) {
                recordedVerdicts.add(verdict + ":" + reviewRef + ":" + commit + ":" + reviewUrl);
            }
        };
        saga.labelFailures = new dev.codespire.orchestrator.attention.LabelFailures() {
            @Override
            public void record(String reviewId, String commit, String reason) {
                recordedLabelFailures.add(commit + ":" + reason);
            }
        };
        saga.checksWaits = SagaRepositoryFakes.heldOn(unfinishedChecksOn,
                new dev.codespire.orchestrator.review.checks.ChecksWaitStore.Hold(FIRST_RUN, checksReadFailure));
        saga.repositories = new dev.codespire.orchestrator.repository.RepositoryRegistry() {
            @Override
            public Optional<Boolean> reviewerMayApprove(UUID id) {
                return setting;
            }

            @Override
            public Optional<BlockApprovalAt> blockApprovalAt(UUID id) {
                return level;
            }

            @Override
            public Optional<Boolean> verdictLabels(UUID id) {
                return labels;
            }

            // Round-aware re-review: read by the decision when the level is Minor.
            @Override
            public Optional<dev.codespire.orchestrator.repository.SeverityLadder> ladderOf(UUID id) {
                return ladder;
            }
        };
        saga.repositoryAccounts = new dev.codespire.orchestrator.repository.RepositoryAccounts() {
            @Override
            public boolean reviewerIdentityKnown(UUID repositoryId) {
                return identityKnown;
            }
        };
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("packed-cred");
            }
        };
        saga.keyUse = new dev.codespire.orchestrator.llm.InMemoryKeyUse(); // every charge reads the round's key
        saga.llmModels = new LlmModelRegistry() {
            @Override
            public List<ChargeLine> priceCall(String model, ModelUsage usage) {
                return List.of();
            }
        };
        saga.runs = new dev.codespire.orchestrator.llm.ReviewRuns() {
            // Round-aware re-review: the posted reviews this test sets; none by default, so today's rule.
            @Override
            public java.util.OptionalInt postedReviews(String reviewId) {
                return posted;
            }

            @Override
            public int currentRun(String reviewId) {
                return FIRST_RUN;
            }

            @Override
            public int roundOrUnknown(String reviewId) {
                return round;
            }
        };
        saga.earlierRuns = HarnessSagaFakes.earlierRuns(saga);
        return saga;
    }

    private static final dev.codespire.orchestrator.memory.PreferenceFilter NO_PREFERENCES =
            new dev.codespire.orchestrator.memory.PreferenceFilter() {
                @Override
                public Filtered apply(RepoRef repo, ReviewResult result) {
                    return new Filtered(result, List.of());
                }
            };

    private static final dev.codespire.orchestrator.readmodel.FindingProjection SILENT_FINDINGS =
            new dev.codespire.orchestrator.readmodel.FindingProjection() {
                @Override
                public void recordGenerated(String reviewId, int round, String commit,
                        List<dev.codespire.contract.review.Finding> findings) {
                }

                @Override
                public void recordThreadRefs(String reviewId, List<CommentsPosted.PostedInline> posted) {
                }

                @Override
                public void recordVerdicts(String reviewId, int round,
                        List<dev.codespire.contract.review.FindingVerdict> verdicts) {
                }

                @Override
                public void markSuppressed(String reviewId, int round,
                        dev.codespire.orchestrator.readmodel.SuppressionBatch batch) {
                }
            };
}
