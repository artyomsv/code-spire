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

abstract class PostHoldFixture {
    /** The run token the fixture's projection reports for the current run. */
    static final String CURRENT_RUN = "TEST-run-7";

    final ResultSagaVerdictFixture fixture = new ResultSagaVerdictFixture();
    final RecordingPosts posts = new RecordingPosts();

    ResultSaga saga() {
        ResultSaga saga = fixture.saga();
        saga.postPending = posts;
        return saga;
    }

    /** The fixture's saga with a projection, a budget and a failure path that touch no database. */
    ResultSaga endingSaga(int maxAttempts) {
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

    static CommentsPosted commentsPosted(String runToken) {
        return new CommentsPosted(REVIEW_ID, 412L, COMMIT, "summary-1",
                List.of(new CommentsPosted.PostedInline("discussion-1", "src/App.java", 9)), List.of())
                .withRunToken(runToken);
    }

    static CommentsPosted approved(String runToken) {
        return commentsPosted(runToken).withPostedReview(ReviewVerdict.APPROVE, "501", "https://forge.example.test/TEST/501");
    }

    static ReviewFailed failure(boolean retryable) {
        return new ReviewFailed(REVIEW_ID, COMMIT, "post-comments", "TEST-boom", retryable, 1).withRunToken(CURRENT_RUN);
    }

    /** What the saga holds and releases; nothing reaches a database. */
    static final class RecordingPosts extends PostPendingStore {
        final List<ActionCommand.PostComments> held = new ArrayList<>();
        final List<String> released = new ArrayList<>();

        final List<String> failures = new ArrayList<>();
        java.time.Instant deadline;
        String waitReason;
        boolean offline;
        final List<Integer> scheduled = new ArrayList<>();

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
        boolean fail(PostRun run, String note, Pause pause) {
            deadline = pause.due();
            waitReason = pause.reason();
            failures.add(note);
            return true;
        }

        @Override
        boolean schedule(PostRun run, int attempt, Pause pause) {
            deadline = pause.due();
            waitReason = pause.reason();
            scheduled.add(attempt);
            return true;
        }
    }
}
