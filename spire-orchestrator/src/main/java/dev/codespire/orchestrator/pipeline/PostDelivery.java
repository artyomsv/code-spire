package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.readmodel.ReviewProjection;

import java.time.Instant;
import java.util.Optional;

/** Posting effects run under the same round lock as a forced re-run. Generation already owns it. */
final class PostDelivery {
    private final ResultSaga saga;
    private final PostPendingStore store;

    PostDelivery(ResultSaga saga) {
        this.saga = saga;
        store = saga.postPending;
    }

    void locked(String id, Runnable action) {
        if (store == null) action.run(); // isolated saga fixtures
        else store.underLock(id, action);
    }

    boolean send(PostComments post) {
        if (store != null && !store.hold(post)) return false;
        Optional<String> credential = saga.workerCredentials.packForReview(post.reviewId());
        if (credential.isEmpty()) {
            saga.timeline.record("result", "skipped:PostComments", post.reviewId(), "Provider unavailable");
            if (store != null) fail(PostRun.of(post), "Review posting failed because the provider is unavailable.");
            return false;
        }
        saga.commands.emit(post.withScmCredential(credential.orElseThrow()));
        if (store != null) store.dispatched(PostRun.of(post));
        return true;
    }

    void progress(dev.codespire.contract.event.IntegrationEvent.PostProgress progress) {
        if (store != null && progress.runToken() != null && progress.resumeAt() != null) {
            saga.projection.pace(progress);
        }
    }

    void failed(ReviewFailed failure) {
        PostRun run = new PostRun(failure.reviewId(), failure.commit(), failure.runToken());
        if (store == null || !store.revision(run, failure.dispatchRevision())) return;
        int attempt = store.failureAttempt(run);
        if (attempt == 0) return;
        int budget = saga.maxAttempts();
        saga.projection.appendEvent(run.reviewId(), "result", "ReviewFailed", "failed at post-comments");
        Instant now = saga.postClock.instant();
        Instant due = now.plus(saga.reviewPolicy.retryDelay(attempt + 1));
        Integer seconds = failure.retryAfterSeconds();
        if (seconds != null && seconds > 0 && now.plusSeconds(seconds).isAfter(due)) {
            due = now.plusSeconds(seconds);
        }
        String reason = failure.contentCreationLimited() ? "content_creation" : "backoff";
        if (failure.retryable() && attempt < budget && saga.workerCredentials.packForReview(run.reviewId()).isPresent()) {
            store.schedule(run, attempt + 1, due, reason);
        } else {
            String note = failure.retryable() && attempt >= budget
                    ? "Review posting failed after " + attempt + " attempts. Automatic retries have stopped."
                    : "Review posting failed. Check the provider connection and posting permissions.";
            if (failure.contentCreationLimited()) {
                note = failure.retryable()
                        ? "Content creation limited. Automatic retries stopped. Retry posting after the wait."
                        : "Content creation limited. No smaller submission is available. Retry posting after the limit resets.";
            }
            fail(run, note, due, reason);
        }
        if (failure.credentialRejected()) saga.markCredentialRejected(run.reviewId());
    }

    private void fail(PostRun run, String note) {
        fail(run, note, null, null);
    }

    private void fail(PostRun run, String note, Instant due, String reason) {
        if (store.fail(run, note, due, reason)) {
            saga.lifecycle.handle(run.reviewId(), new RecordCommand.RecordFailure(run.commit(), "post-comments", false));
        }
    }

    void posted(CommentsPosted e) {
        PostRun run = new PostRun(e.reviewId(), e.commit(), e.runToken());
        if (store == null) {
            project(e);
            return;
        }
        if (!store.revision(run, e.dispatchRevision()) || !store.pending(run)) return;
        var state = saga.lifecycle.currentState(e.reviewId());
        if (!state.isReviewing() || !e.commit().equals(state.currentCommit())) return;
        store.complete(run, () -> project(e));
    }

    private void project(CommentsPosted e) {
        saga.projection.appendEvent(e.reviewId(), "result", "CommentsPosted", e.inline().size() + " inline comments");
        saga.projection.updateStage(e.reviewId(), ReviewProjection.STAGE_POSTING);
        recordThreads(e);
        saga.findings.recordThreadRefs(e.reviewId(), e.inline());
        saga.projection.recordPosted(e.reviewId(), e.commit(), e.summaryThreadRef(), e.runToken());
        if (e.postedVerdict() != null) {
            saga.projection.recordPostedVerdict(e.reviewId(), e.commit(), e.postedVerdict(), e.reviewRef(), e.reviewUrl());
        }
        saga.labelFailures.record(e.reviewId(), e.commit(), e.labelFailure());
        // Publish completion only after all thread and verdict writes have succeeded.
        saga.lifecycle.handle(e.reviewId(), new RecordCommand.RecordCommentsPosted(
                e.commit(), e.summaryThreadRef(), e.inline().size()));
    }

    void recordThreads(CommentsPosted e) {
        for (CommentsPosted.PostedInline inline : e.inline()) {
            saga.threads.markFindingThread(e.reviewId(), new ThreadRef(inline.threadRef()), inline.path(), inline.line());
        }
        saga.threads.markSummaryThread(e.reviewId(), new ThreadRef(e.summaryThreadRef()));
        for (CommentsPosted.ThreadOutcome outcome : e.threadOutcomes()) {
            if (outcome.resolved()) saga.threads.markResolved(e.reviewId(), new ThreadRef(outcome.threadRef()));
            saga.projection.appendEvent(e.reviewId(), "result",
                    outcome.resolved() ? "ThreadResolved" : "ThreadReplied",
                    outcome.status().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' '), outcome.threadRef());
        }
    }
}
