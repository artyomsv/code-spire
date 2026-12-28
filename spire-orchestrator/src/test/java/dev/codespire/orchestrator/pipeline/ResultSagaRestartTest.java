package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewFailurePhase;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.review.restart.ReviewRestart;
import dev.codespire.orchestrator.review.restart.ReviewRestarts;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
            public Optional<ReviewRestart> schedule(String reviewId, String commit, Duration atLeast) {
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
