package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.readmodel.CurrentRunHeader;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import dev.codespire.orchestrator.review.run.HarnessReviewStart;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.COMMIT;
import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The post the saga holds until it is on the forge (V142): held as sent, kept for a scheduled retry, and released when
 * the post lands or the review ends, by a failure or a refusal, so no copy of the findings outlives its review.
 */
class ResultSagaPostHoldTest {

    /** The run token the fixture's projection reports for the current run. */
    private static final String CURRENT_RUN = "TEST-run-7";

    private final ResultSagaVerdictFixture fixture = new ResultSagaVerdictFixture();
    private final RecordingPosts posts = new RecordingPosts();

    @Test
    void reviewGenerated_holdsThePostItSends() {
        ResultSaga saga = saga();

        saga.on(ResultSagaVerdictFixture.generated());

        ActionCommand.PostComments sent = assertInstanceOf(ActionCommand.PostComments.class, fixture.emitted.getLast());
        assertEquals(List.of(sent), posts.held);
    }

    @Test
    void commentsPosted_releasesTheHeldPost() {
        saga().on(commentsPosted(CURRENT_RUN));

        assertEquals(List.of(REVIEW_ID), posts.released);
    }

    /** An earlier run's late post completes nothing, so it must not drop the current run's held post. */
    @Test
    void anEarlierRunsCommentsPosted_keepsTheHeldPost() {
        saga().on(commentsPosted("TEST-earlier-run"));

        assertTrue(posts.released.isEmpty(), posts.released.toString());
    }

    /** The same commit, so only the run tells them apart: a late approval must not replace the newer verdict. */
    @Test
    void anEarlierRunsCommentsPosted_leavesTheVerdictAndTheLabelNote() {
        saga().on(approved("TEST-earlier-run"));

        assertTrue(fixture.recordedVerdicts.isEmpty(), fixture.recordedVerdicts.toString());
        assertTrue(fixture.recordedLabelFailures.isEmpty(), fixture.recordedLabelFailures.toString());
        saga().on(approved(CURRENT_RUN));
        assertEquals(1, fixture.recordedVerdicts.size());
    }

    /** The step is stored: an error here would replay it, and a replayed failure would use up one more attempt. */
    @Test
    void aLockThatFailsToEnd_doesNotFailTheRecordedResult() {
        ResultSaga saga = saga();
        saga.earlierRuns = HarnessSagaFakes.earlierRuns(saga, new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                work.get();
                throw new IllegalStateException("TEST the commit of the lock failed");
            }
        });

        saga.on(commentsPosted(CURRENT_RUN));

        assertEquals(1, fixture.handledCommands.size());
        assertEquals(List.of(REVIEW_ID), posts.released);
    }

    /** The re-run that got the round lock first replaced this run: the check is made under the lock, not before it. */
    @Test
    void aPostWhoseRunWasReplacedBeforeTheLock_completesNothing() {
        AtomicBoolean replaced = new AtomicBoolean();
        ResultSaga saga = saga();
        saga.earlierRuns = HarnessSagaFakes.earlierRuns(saga, new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                replaced.set(true);
                return work.get();
            }
        });
        saga.earlierRuns.header = headerThatSays(replaced::get);

        saga.on(commentsPosted(CURRENT_RUN));

        assertTrue(fixture.handledCommands.isEmpty(), fixture.handledCommands.toString());
        assertTrue(posts.released.isEmpty(), posts.released.toString());
    }

    /** A guess would let an earlier run's post end the current round: the event is replayed instead. */
    @Test
    void aPostWhoseRunCannotBeRead_completesNothing() {
        ResultSaga saga = saga();
        saga.earlierRuns.header = headerThatSays(() -> {
            throw new IllegalStateException("TEST no database");
        });

        assertThrows(IllegalStateException.class, () -> saga.on(commentsPosted(CURRENT_RUN)));

        assertTrue(fixture.handledCommands.isEmpty(), fixture.handledCommands.toString());
    }

    private static CurrentRunHeader headerThatSays(BooleanSupplier replaced) {
        return new CurrentRunHeader() {
            @Override
            public boolean isReplaced(String reviewId, String runToken) {
                return replaced.getAsBoolean();
            }
        };
    }

    @Test
    void aTerminalFailure_releasesTheHeldPost() {
        ResultSaga saga = endingSaga(3);

        saga.onReviewFailed(failure(false), FailureOutlook.STAYS);

        assertEquals(List.of(REVIEW_ID), posts.released);
    }

    /** A scheduled retry sends the held post again, so it stays held until then. */
    @Test
    void aRetryableFailureWithBudget_keepsTheHeldPost() {
        ResultSaga saga = endingSaga(3);
        saga.workerCredentials = new dev.codespire.orchestrator.provider.WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed");
            }
        };

        saga.onReviewFailed(failure(true), FailureOutlook.STAYS);

        assertTrue(posts.released.isEmpty(), posts.released.toString());
    }

    /** A cap refusal of a later head ends the review: an earlier run's held post must not outlive it. */
    @Test
    void aCapRefusal_releasesTheHeldPost() {
        ResultSaga saga = endingSaga(3);

        saga.refuseForTest(REVIEW_ID, COMMIT, "diff", 1, CapRefusal.diffTooLarge(900, 1));

        assertEquals(List.of(REVIEW_ID), posts.released);
    }

    @Test
    void aHarnessRefusal_releasesTheHeldPost() {
        ResultSaga saga = endingSaga(3);

        saga.acceptHarnessRefusal(REVIEW_ID, COMMIT, new HarnessReviewStart.Refused("TEST-harness", "TEST-reason"));

        assertEquals(List.of(REVIEW_ID), posts.released);
    }

    private ResultSaga saga() {
        ResultSaga saga = fixture.saga();
        saga.postPending = posts;
        return saga;
    }

    /** The fixture's saga with a projection, a budget and a failure path that touch no database. */
    private ResultSaga endingSaga(int maxAttempts) {
        ResultSaga saga = saga();
        saga.terminalFailures = SagaRepositoryFakes.terminalFailures(SagaRepositoryFakes.noRestarts(new ArrayList<>()));
        saga.reviewPolicy = new ReviewPolicy() {
            @Override
            public int maxAttempts() {
                return maxAttempts;
            }

            @Override
            public java.time.Duration retryDelay(int attempt) {
                return java.time.Duration.ofSeconds(5);
            }
        };
        saga.projection = new TestRepositoryProjection() {
            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
            }

            @Override
            public int currentAttempt(String reviewId) {
                return 1;
            }

            @Override
            public void scheduleRetry(String reviewId, int attempt, String note, java.time.Instant dueAt) {
            }

            @Override
            public void clearScheduledRetry(String reviewId) {
            }

            @Override
            public void projectTerminalFailure(String reviewId, int stage, String note, String error) {
            }

            @Override
            public void updateStatus(String reviewId, String status, int stage) {
            }

            @Override
            public void setNote(String reviewId, String note) {
            }

            @Override
            public void setHarnessRefusal(String reviewId, String reason) {
            }
        };
        return saga;
    }

    private static CommentsPosted commentsPosted(String runToken) {
        return new CommentsPosted(REVIEW_ID, 412L, COMMIT, "summary-1",
                List.of(new CommentsPosted.PostedInline("discussion-1", "src/App.java", 9)), List.of())
                .withRunToken(runToken);
    }

    private static CommentsPosted approved(String runToken) {
        return commentsPosted(runToken).withPostedReview(ReviewVerdict.APPROVE, "501", "https://forge.example.test/TEST/501");
    }

    private static ReviewFailed failure(boolean retryable) {
        return new ReviewFailed(REVIEW_ID, COMMIT, "post-comments", "TEST-boom", retryable, 1);
    }

    /** What the saga holds and releases; nothing reaches a database. */
    private static final class RecordingPosts extends PostPendingStore {
        private final List<ActionCommand.PostComments> held = new ArrayList<>();
        private final List<String> released = new ArrayList<>();

        @Override
        public void hold(ActionCommand.PostComments post) {
            held.add(post);
        }

        @Override
        public Optional<ActionCommand.PostComments> heldFor(String reviewId, String commit, String runToken) {
            return Optional.empty();
        }

        @Override
        public void done(String reviewId) {
            released.add(reviewId);
        }
    }
}
