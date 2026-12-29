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

/** Delivery belongs to one run even when a replacement reviews the same commit. */
class ResultSagaPostHoldTest {

    /** The run token the fixture's projection reports for the current run. */
    private static final String CURRENT_RUN = "TEST-run-7";

    private final ResultSagaVerdictFixture fixture = new ResultSagaVerdictFixture();
    private final RecordingPosts posts = new RecordingPosts();

    @Test
    void progressSchedulesOnlyThePostAndCannotCompleteTheRound() {
        ResultSaga saga = saga();
        var due = java.time.Instant.parse("2026-12-24T12:01:00Z");
        var waits = new ArrayList<java.time.Instant>();
        saga.projection = new TestRepositoryProjection() {
            @Override public void pace(dev.codespire.contract.event.IntegrationEvent.PostProgress e) {
                waits.add(e.resumeAt());
            }
        };
        saga.on(new dev.codespire.contract.event.IntegrationEvent.PostProgress(REVIEW_ID, COMMIT, CURRENT_RUN, 1, 0, due));
        saga.on(commentsPosted(CURRENT_RUN).withDispatchRevision(9));
        assertEquals(List.of(due), waits);
        assertTrue(posts.released.isEmpty());
        assertTrue(posts.scheduled.isEmpty());
        assertTrue(fixture.handledCommands.isEmpty());
        assertTrue(fixture.emitted.isEmpty());
    }

    @Test
    void reviewGenerated_holdsThePostItSends() {
        ResultSaga saga = saga();

        saga.on(ResultSagaVerdictFixture.generated());

        ActionCommand.PostComments sent = assertInstanceOf(ActionCommand.PostComments.class, fixture.emitted.getLast());
        assertEquals(List.of(sent.withScmCredential(null)), posts.held);
        saga.on(ResultSagaVerdictFixture.generated());
        assertEquals(1, fixture.emitted.size());
        assertEquals(1, posts.held.size());
    }

    @Test
    void aFailedHoldCannotDispatch() {
        posts.offline = true;
        ResultSaga saga = saga();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> saga.on(ResultSagaVerdictFixture.generated()));
        assertTrue(fixture.emitted.isEmpty());
    }

    @Test
    void commentsPosted_releasesTheHeldPost() {
        ResultSaga saga = saga();
        saga.on(commentsPosted(CURRENT_RUN));
        saga.on(commentsPosted(CURRENT_RUN));
        saga.on(commentsPosted("TEST-earlier-run"));
        assertEquals(1, fixture.handledCommands.size());
        assertEquals(1, fixture.timelineLines.stream().filter(line -> line.startsWith("CommentsPosted ")).count());

        assertEquals(List.of(REVIEW_ID), posts.released);
    }

    @Test
    void failedThreadWriteDoesNotAdvanceTheRoundAndReplayFinishesOnce() {
        ResultSaga saga = saga();
        var threads = saga.threads;
        saga.threads = new dev.codespire.orchestrator.readmodel.ReviewThreadView() {
            @Override
            public void markFindingThread(String id, dev.codespire.contract.scm.ThreadRef thread, String path, int line) {
                throw new IllegalStateException("TEST interrupted thread write");
            }
        };
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> saga.on(commentsPosted(CURRENT_RUN)));
        assertTrue(fixture.handledCommands.isEmpty());
        assertTrue(posts.released.isEmpty());
        saga.threads = threads;
        saga.on(commentsPosted(CURRENT_RUN));
        saga.on(commentsPosted(CURRENT_RUN));
        assertEquals(1, fixture.handledCommands.size());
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
    void aTerminalFailure_keepsTheHeldPost() {
        ResultSaga saga = endingSaga(3);

        saga.onReviewFailed(failure(false), FailureOutlook.STAYS);
        assertTrue(posts.released.isEmpty());
        assertEquals(1, posts.failures.size());
    }

    @Test
    void contentWaitSurvivesDuplicateFailureAndExhaustion() {
        ResultSaga saga = endingSaga(2);
        var start = java.time.Instant.parse("2026-12-24T12:00:00Z");
        saga.postClock = java.time.Clock.fixed(start, java.time.ZoneOffset.UTC);
        var limited = failure(true).withPostingLimit(true, 86400);
        saga.onReviewFailed(limited, FailureOutlook.STAYS);
        saga.onReviewFailed(limited.withPostingLimit(true, 1), FailureOutlook.STAYS);
        assertEquals(List.of(2), posts.scheduled);
        assertEquals(start.plusSeconds(86400), posts.deadline);
        assertEquals("content_creation", posts.waitReason);
        saga.postClock = java.time.Clock.fixed(posts.deadline, java.time.ZoneOffset.UTC);
        saga.onReviewFailed(limited.withDispatchRevision(1), FailureOutlook.STAYS);
        assertEquals(start.plusSeconds(172800), posts.deadline);
        assertEquals(List.of(2), posts.scheduled, "the last attempt must not schedule a third");
        assertEquals(1, posts.failures.size());
        assertTrue(posts.released.isEmpty());
    }

    @Test
    void aRefusedPostWithASavedCommandRetriesOnlyPosting() {
        ResultSaga saga = endingSaga(3);
        var start = java.time.Instant.parse("2026-12-24T12:00:00Z");
        saga.postClock = java.time.Clock.fixed(start, java.time.ZoneOffset.UTC);
        var refusal = new ReviewFailed(REVIEW_ID, COMMIT, "post-refused", "TEST-limit", true, 1)
                .withPosting(CURRENT_RUN, 3600);
        saga.onReviewFailed(refusal, FailureOutlook.CAN_GO_AWAY);
        assertEquals(List.of(2), posts.scheduled);
        assertEquals(start.plusSeconds(3600), posts.deadline);
        assertTrue(fixture.emitted.isEmpty());
    }

    @Test
    void shortOrMissingDelayUsesPolicy() {
        ResultSaga saga = endingSaga(4);
        var start = java.time.Instant.parse("2026-12-24T12:00:00Z");
        saga.postClock = java.time.Clock.fixed(start, java.time.ZoneOffset.UTC);
        saga.onReviewFailed(failure(true).withPostingLimit(true, 1), FailureOutlook.STAYS);
        assertEquals(start.plusSeconds(5), posts.deadline);
        saga.postClock = java.time.Clock.fixed(posts.deadline, java.time.ZoneOffset.UTC);
        saga.onReviewFailed(failure(true).withPostingLimit(true, null).withDispatchRevision(1), FailureOutlook.STAYS);
        assertEquals(start.plusSeconds(10), posts.deadline);
    }

    @Test
    void exhaustedBudgetKeepsPostWithoutSchedulingAnotherReview() {
        endingSaga(1).onReviewFailed(failure(true), FailureOutlook.CAN_GO_AWAY);
        assertTrue(posts.failures.getFirst().contains("stopped"));
        assertTrue(posts.released.isEmpty());
        assertTrue(fixture.emitted.isEmpty());
    }

    @Test
    void staleAndUntaggedPostingFailuresAreIgnored() {
        ResultSaga saga = endingSaga(3);
        saga.on(failure(false).withRunToken("old"));
        saga.on(failure(true).withRunToken(null));
        assertTrue(posts.failures.isEmpty());
        assertTrue(posts.scheduled.isEmpty());
        assertTrue(fixture.handledCommands.isEmpty());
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
        assertEquals(List.of(2), posts.scheduled);

        assertTrue(posts.released.isEmpty(), posts.released.toString());
    }

    @Test
    void refusalsCannotDeleteAnotherRunsPost() {
        ResultSaga saga = endingSaga(3);
        saga.refuseForTest(REVIEW_ID, COMMIT, "diff", 1, CapRefusal.diffTooLarge(900, 1));
        saga.acceptHarnessRefusal(REVIEW_ID, COMMIT, new HarnessReviewStart.Refused("TEST-harness", "TEST-reason"));
        assertTrue(posts.released.isEmpty());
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
        return new ReviewFailed(REVIEW_ID, COMMIT, "post-comments", "TEST-boom", retryable, 1).withRunToken(CURRENT_RUN);
    }

    /** What the saga holds and releases; nothing reaches a database. */
    private static final class RecordingPosts extends PostPendingStore {
        private final List<ActionCommand.PostComments> held = new ArrayList<>();
        private final List<String> released = new ArrayList<>();

        private final List<String> failures = new ArrayList<>();
        private java.time.Instant deadline;
        private String waitReason;
        private boolean offline;
        private final List<Integer> scheduled = new ArrayList<>();

        @Override void underLock(String id, Runnable work) { work.run(); }
        @Override boolean reached(String id, String commit) { return !held.isEmpty(); }
        @Override boolean revision(PostRun run, int revision) { return revision == scheduled.size() && failures.isEmpty() && pending(run); }
        @Override boolean pending(PostRun run) { return released.isEmpty() && run.equals(new PostRun(REVIEW_ID, COMMIT, CURRENT_RUN)); }
        @Override int failureAttempt(PostRun run) { return pending(run) ? scheduled.size() + 1 : 0; }
        @Override void dispatched(PostRun run) { assertTrue(pending(run)); }
        @Override void done(PostRun run) { released.add(run.reviewId()); }

        @Override
        boolean hold(ActionCommand.PostComments post) {
            if (offline) throw new IllegalStateException("unavailable");
            held.add(post);
            return true;
        }

        @Override
        boolean fail(PostRun run, String note, java.time.Instant due, String reason) {
            deadline = due;
            waitReason = reason;
            failures.add(note);
            return true;
        }

        @Override
        boolean schedule(PostRun run, int attempt, java.time.Instant due, String reason) {
            deadline = due;
            waitReason = reason;
            scheduled.add(attempt);
            return true;
        }
    }
}
