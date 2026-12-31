package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewFailurePhase;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.ReviewRunBinding.Kind;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import dev.codespire.orchestrator.review.restart.RestartFakes;
import dev.codespire.orchestrator.review.restart.ReviewRestart;
import dev.codespire.orchestrator.review.restart.ReviewRestarts;
import dev.codespire.orchestrator.review.run.RealHarnessResults;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which failures {@link ResultSaga} offers for an automatic restart (V139), and when: before the review ends. */
class ResultSagaRestartTest {

    private static final String CURRENT_TOKEN = "TEST-current-token";

    private final HarnessSagaProjection projection = new HarnessSagaProjection() {
        /** The run that posts now; the real read opens a database. */
        @Override
        public Optional<String> runTokenOf(String reviewId) {
            readUnderLock.add(lockHeld);
            return Optional.of(CURRENT_TOKEN);
        }
    };
    private final List<RecordCommand> recorded = new ArrayList<>();
    /** The commits whose failure was offered for a restart. */
    private final List<String> offered = new ArrayList<>();
    /** For each read of the current run's token: whether the round lock was held. */
    private final List<Boolean> readUnderLock = new ArrayList<>();
    private boolean lockHeld;
    private final List<FailureOutlook> outlooks = new ArrayList<>();
    /** How long each offered restart has to wait at least. */
    private final List<Duration> waits = new ArrayList<>();
    private final List<Boolean> offeredUnderLock = new ArrayList<>();
    /** What was recorded on the aggregate, and shown as failed, when the restart was scheduled. */
    private final List<Integer> recordedWhenOffered = new ArrayList<>();

    /** A crash between the two then redelivers the failure, and never loses the restart. */
    @Test
    void aTransientFailureWithItsBudgetSpentIsOfferedARestartBeforeTheReviewEnds() {
        saga(1).on(failure(true));

        assertEquals(List.of(COMMIT), offered);
        assertEquals(List.of(0), recordedWhenOffered, "scheduled first");
        assertEquals(1, recorded.size(), "and the aggregate still ends: " + recorded);
        assertEquals(List.of("Failed at generate."), projection.terminalFailures, "the note does not ask for a person");
    }

    @Test
    void aPermanentFailureIsNeverOfferedARestart() {
        saga(3).on(failure(false));

        assertTrue(offered.isEmpty(), offered.toString());
        assertEquals(List.of("Failed terminally at generate."), projection.terminalFailures);
    }

    /** The quick retry of ADR-016 comes first: a restart is only for the failure that ends the round. */
    @Test
    void aFailureThatIsRetriedIsNotOfferedARestart() {
        saga(3).on(failure(true));

        assertTrue(offered.isEmpty(), offered.toString());
        assertEquals(List.of(2), projection.retries);
    }

    /** A restart inside the time the forge asked for would be refused again, after a new paid review. */
    @Test
    void aRefusedReviewIsOfferedARestartNotBeforeTheForgeTakesItAgain() {
        saga(1).on(refused(CURRENT_TOKEN));

        assertEquals(List.of(Duration.ofHours(1)), waits);
        assertEquals(1, recorded.size());
        assertEquals(List.of(true), readUnderLock, "a re-run cannot start between the check and the end of the round");
        assertEquals(List.of(true), offeredUnderLock);
    }

    /** The restarted round is on the same head, so only the token tells the refusal of the round before it apart. */
    @Test
    void aRefusalOfAnEarlierRunEndsNothing() {
        saga(1).on(refused("TEST-earlier-token"));

        assertTrue(offered.isEmpty(), offered.toString());
        assertTrue(recorded.isEmpty(), recorded.toString());
        assertTrue(projection.terminalFailures.isEmpty(), projection.terminalFailures.toString());
    }

    @Test
    void aSafetyRefusalOffersOnlyTheLimitedRestartBeforeSettlingTheFailedRound() {
        ReviewFailed failed = new ReviewFailed(REVIEW_ID, COMMIT, "harness-review", "TEST-error", false, 1);
        saga(3).acceptHarnessFailure(failed, FailureOutlook.ofRunCause("PROMPT_SAFETY_REFUSED"));

        assertEquals(List.of(FailureOutlook.PROMPT_SAFETY_REFUSED), outlooks);
        assertEquals(List.of(0), recordedWhenOffered);
        assertEquals(List.of(Duration.ZERO), waits);
        assertEquals(List.of(new RecordCommand.RecordFailure(COMMIT, "harness-review", false)), recorded);
        assertEquals(List.of("Failed at harness-review."), projection.terminalFailures);
        assertTrue(projection.retries.isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"REVIEW", "RECONCILE"})
    void bothHarnessKindsShareOneRestartEvenAfterAManualRun(Kind first) {
        ResultSaga saga = saga(3);
        AtomicInteger round = new AtomicInteger(1);
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded, round::get);
        ReviewRestarts restarts = RestartFakes.scheduling(saga.lifecycle);
        saga.terminalFailures = SagaRepositoryFakes.terminalFailures(restarts);

        refuse(saga, first, round.get());
        refuse(saga, first == Kind.REVIEW ? Kind.RECONCILE : Kind.REVIEW, round.incrementAndGet());
        restarts.forget(REVIEW_ID);
        refuse(saga, first, round.incrementAndGet());

        assertEquals(List.of("Failed at harness-review.", "Failed terminally at harness-review.",
                "Failed terminally at harness-review."), projection.terminalFailures);
        assertEquals(3, recorded.size());
        assertTrue(projection.retries.isEmpty());
    }

    private static void refuse(ResultSaga saga, Kind kind, int round) {
        ReviewRunBinding binding = new ReviewRunBinding(REVIEW_ID, kind, HarnessSagaFakes.PR, COMMIT, "TEST-slot", round);
        RealHarnessResults.inRound(saga, HarnessSagaFakes.commands(new ArrayList<>()), round)
                .accept(new RunResult.RunFailed("TEST-run-" + round, "PROMPT_SAFETY_REFUSED", "TEST-detail",
                        false, null, List.of()), binding);
    }

    @Test
    void anAgentFailureCannotRestartFromItsDetail() {
        ReviewFailed failed = new ReviewFailed(REVIEW_ID, COMMIT, "harness-review", "PROMPT_SAFETY_REFUSED", false, 1);
        saga(3).acceptHarnessFailure(failed, FailureOutlook.ofRunCause("AGENT_FAILED"));
        assertTrue(offered.isEmpty());
        assertEquals(List.of("Failed terminally at harness-review."), projection.terminalFailures);
    }

    private static ReviewFailed refused(String runToken) {
        return new ReviewFailed(REVIEW_ID, COMMIT, ReviewFailurePhase.POST_REFUSED, "TEST-limit", true, 1)
                .withPosting(runToken, 3600);
    }

    private static ReviewFailed failure(boolean retryable) {
        return new ReviewFailed(REVIEW_ID, COMMIT, "generate", "TEST-error", retryable, 1);
    }

    /** The run is on attempt 1 of {@code maxAttempts}. */
    private ResultSaga saga(int maxAttempts) {
        ResultSaga saga = new ResultSaga();
        saga.keyFeedback = new RecordingKeyFeedback(); // every generate failure asks for its key to be checked
        saga.runs = new dev.codespire.orchestrator.llm.NoRoundRuns() {
            /** The round that key is recorded under; the real read opens a database. */
            @Override
            public int currentRun(String reviewId) {
                return FIRST_RUN;
            }
        };
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded);
        saga.timeline = HarnessSagaFakes.timeline(new ArrayList<>());
        saga.projection = projection;
        saga.earlierRuns = HarnessSagaFakes.earlierRuns(saga, new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                lockHeld = true;
                try {
                    return work.get();
                } finally {
                    lockHeld = false;
                }
            }
        });
        HarnessSagaFakes.wireRepository(saga);
        saga.terminalFailures = SagaRepositoryFakes.terminalFailures(scheduling());
        saga.reviewPolicy = new ReviewPolicy() {
            @Override
            public int maxAttempts() {
                return maxAttempts;
            }

            @Override
            public Duration retryDelay(int attempt) {
                return Duration.ofSeconds(1);
            }
        };
        return saga;
    }

    private ReviewRestarts scheduling() {
        return new ReviewRestarts() {
            @Override
            public Optional<ReviewRestart> schedule(String reviewId, String commit, Duration atLeast,
                                                    FailureOutlook outlook) {
                outlooks.add(outlook);
                offered.add(commit);
                waits.add(atLeast);
                offeredUnderLock.add(lockHeld);
                recordedWhenOffered.add(recorded.size() + projection.terminalFailures.size());
                return Optional.of(new ReviewRestart(new ReviewRestart.Failure(reviewId, commit, 1), 1, Instant.EPOCH,
                        Instant.EPOCH, ReviewRestart.State.SCHEDULED));
            }
        };
    }
}
