package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.run.HarnessReviewLaunch;
import dev.codespire.orchestrator.review.run.HarnessReviewStart;
import dev.codespire.orchestrator.review.run.RealHarnessResults;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

abstract class HarnessResultFixture {
    static final String OLD_COMMIT = "fedcba9876543210fedcba9876543210fedcba98";

    /** What the launch answers a prepared review. */
    HarnessReviewStart.Decision launchDecision = new HarnessReviewStart.Started("TEST-run-1", "TEST-harness");

    final List<HarnessReviewPrepared> launched = new ArrayList<>();

    /** What the review row says about the pull request; null makes the read fail. */
    String prState = "OPEN";

    final HarnessSagaProjection projection = new HarnessSagaProjection();
    final List<ActionCommand> emitted = new ArrayList<>();
    final List<RecordCommand> recorded = new ArrayList<>();
    final List<String> timelineLines = new ArrayList<>();

    ReviewLifecycleService stoppableLifecycle() {
        return new ReviewLifecycleService() {
            private boolean stopped;

            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                recorded.add(command);
                stopped |= command instanceof RecordCommand.CancelReview;
                return List.of();
            }

            @Override
            public ReviewState currentState(String reviewId) {
                ReviewState.Status status = stopped ? ReviewState.Status.CANCELLED : ReviewState.Status.REVIEWING;
                return new ReviewState(reviewId, HarnessSagaFakes.REPO, PR, status, COMMIT, Set.of(), null, Map.of(),
                        Set.of(), 1);
            }
        };
    }

    static HarnessReviewPrepared prepared(String commit) {
        return new HarnessReviewPrepared(REVIEW_ID, PR, commit, 1, ReviewRunBinding.Kind.REVIEW,
                HarnessReviewInputs.NONE);
    }

    static HarnessReviewGenerated harnessGenerated(String commit, List<FindingVerdict> verdicts) {
        return new HarnessReviewGenerated(REVIEW_ID, PR, commit, 1, generated(commit).result(), verdicts);
    }

    static PriorRun prior() {
        return new PriorRun("TEST-prior-commit", "TEST-summary-ref",
                List.of(new PriorFinding("src/TEST.java", 3, Severity.MAJOR, "TEST-message", "TEST-thread")));
    }

    static ReviewGenerated generated(String commit) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), Severity.BLOCKER, null,
                "TEST-message", null);
        return new ReviewGenerated(REVIEW_ID, PR, commit,
                new ReviewResult(List.of(finding), "TEST-summary", ModelUsage.of("TEST-model", 10, 5)));
    }

    ResultSaga saga() {
        ResultSaga saga = new ResultSaga();
        saga.findings = HarnessSagaFakes.SILENT_FINDINGS;
        saga.preferenceFilter = HarnessSagaFakes.NO_PREFERENCES;
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded);
        saga.commands = HarnessSagaFakes.commands(emitted);
        saga.timeline = HarnessSagaFakes.timeline(timelineLines);
        saga.threads = HarnessSagaFakes.silentThreads();
        saga.projection = projection;
        HarnessSagaFakes.wireRepository(saga);
        HarnessSagaFakes.wireCalls(saga);
        saga.harnessLaunch = launch();
        saga.closedDrops = closedDrops(saga);
        // The real one: it reads round 1, as wireCalls does, and hands the finished answer to this saga.
        saga.harnessResults = RealHarnessResults.results(saga, saga.commands);
        return saga;
    }

    /** The real collaborator over the saga's fakes; the pull request's state is {@link #prState}, null a read fault. */
    ClosedPullRequestDrops closedDrops(ResultSaga saga) {
        ClosedPullRequestDrops drops = new ClosedPullRequestDrops();
        drops.lifecycle = saga.lifecycle;
        drops.projection = projection;
        drops.timeline = saga.timeline;
        drops.targets = new FixTargets() {
            @Override
            public Optional<PushTarget> forReview(String reviewId) {
                if (prState == null) {
                    throw new IllegalStateException("TEST read fault");
                }
                return Optional.of(new PushTarget("github", "TEST-WS", "TEST-REPO", PR, "TEST-branch", "main",
                        COMMIT, prState, false));
            }
        };
        return drops;
    }

    /** The real launch funds and dispatches a run; the saga only routes its decision. */
    HarnessReviewLaunch launch() {
        return new HarnessReviewLaunch() {
            @Override
            public HarnessReviewStart.Decision launch(HarnessReviewPrepared prepared) {
                launched.add(prepared);
                return launchDecision;
            }

            /** The real one decides and applies under the review's round lock, a Postgres advisory lock. */
            @Override
            public void launch(HarnessReviewPrepared prepared, Consumer<HarnessReviewStart.Decision> apply) {
                apply.accept(launch(prepared));
            }
        };
    }
}
