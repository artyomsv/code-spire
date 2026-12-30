package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.worker.adapters.WorkerScmClients;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.ScmApiException;
import org.jboss.logging.Logger;

import java.util.Optional;

/** Dispatch or replay one result for a posting revision. */
final class ReviewDelivery {
    private static final Logger LOG = Logger.getLogger(ReviewWorker.class);
    private final ReviewWorker worker;
    private final CommentIdempotencyStore idempotency;
    private final ResultsEmitter results;
    private final ObjectMapper mapper;
    private final java.time.Clock postClock;
    private final LegacyComments legacy;
    private final ReviewText text = new ReviewText();

    ReviewDelivery(ReviewWorker worker) {
        this.worker = worker;
        idempotency = worker.idempotency;
        results = worker.results;
        mapper = worker.mapper;
        postClock = worker.postClock;
        legacy = new LegacyComments(worker);
    }

    void postComments(PostComments command) {
        IntegrationEvent result;
        try {
            if (command.assessment() == null) {
                result = deliver(command, null);
            } else {
                ReviewPartStore store = idempotency.parts();
                ReviewPartStore.Key key = ReviewPart.primary(command);
                result = store.exclusive(key, () -> resume(command, store, key));
            }
        } catch (RuntimeException e) {
            if (e instanceof CheckpointFailure || e instanceof ReviewPartStore.Busy) throw e;
            LOG.warnf(UncertainPost.diagnostic(e), "PostComments failed for %s", command.reviewId());
            results.emit(postFailure(command, WorkerFailures.unwrap(e)));
            return;
        }
        // A broker failure is not a forge refusal. Redelivery reconstructs the same settled event.
        if (result != null) results.emit(result);
    }

    private IntegrationEvent resume(PostComments command, ReviewPartStore store, ReviewPartStore.Key key) {
        ReviewPart part = new ReviewPart(mapper, store, key);
        ReviewPart.Receipt state = part.receipt;
        int revision = command.dispatchRevision();
        if (state.result != null) {
            return revision > state.result.dispatchRevision() ? state.result.withDispatchRevision(revision) : state.result;
        }
        if (state.failure != null && revision == state.failure.dispatchRevision()) return state.failure;
        // A scheduler clock ahead of ours may dispatch before the worker deadline. Return
        // the outstanding wait without spending another attempt or losing the dispatch.
        if (state.failure != null && revision > state.failure.dispatchRevision()
                && revision >= state.revision && postClock.millis() < state.resumeMillis) {
            state.revision = revision + 1;
            part.save();
        }
        if (state.resumeMillis != 0 && (revision < state.revision || postClock.millis() < state.resumeMillis)) {
            return progress(command, state);
        }
        if (revision < state.revision) return null;
        if (revision > state.revision || state.failure != null) {
            state.revision = revision;
            state.failure = null;
            part.save();
        }
        return attempt(command, part, key);
    }

    private IntegrationEvent attempt(PostComments command, ReviewPart part, ReviewPartStore.Key key) {
        int revision = command.dispatchRevision();
        try {
            return deliver(command, part);
        } catch (RuntimeException e) {
            if (e instanceof CheckpointFailure) throw e;
            Throwable cause = WorkerFailures.unwrap(e);
            if (part.receipt.pages == null && !UncertainPost.limited(cause)
                    && ReviewPostRefused.delay(cause) == null) throw e;
            // Reload the last committed cursor. A failed checkpoint may have mutated the in-memory queue.
            ReviewPart saved = new ReviewPart(mapper, idempotency.parts(), key);
            if (saved.receipt.result != null) return saved.receipt.result;
            if (saved.receipt.revision > revision) return progress(command, saved.receipt);
            saved.receipt.failure = postFailure(command, cause);
            rememberDeadline(saved.receipt);
            try {
                saved.save();
            } catch (RuntimeException unavailable) {
                throw new CheckpointFailure(unavailable);
            }
            return saved.receipt.failure;
        }
    }

    private IntegrationEvent.PostProgress progress(PostComments command, ReviewPart.Receipt state) {
        return new IntegrationEvent.PostProgress(command.reviewId(), command.commit(), command.runToken(),
                state.current - 1, command.dispatchRevision(), java.time.Instant.ofEpochMilli(state.resumeMillis),
                state.failure != null && state.failure.contentCreationLimited());
    }

    private IntegrationEvent deliver(PostComments command, ReviewPart part) {
        WorkerScmClients.Clients clients = worker.scm.forCommand(command);
        DiffSource diffSource = clients.diff();
        CommentSink commentSink = clients.comments();
        PullRequest pr = diffSource.fetchPullRequest(command.repo(), command.prId());
        if (!pr.openAt(command.commit())) {
            return new ReviewFailed(command.reviewId(), command.commit(), "post-comments",
                    "Pull request is no longer open on this head.", false, 1)
                    .withRunToken(command.runToken()).withDispatchRevision(command.dispatchRevision());
        }
        if (!PostingRound.admits(idempotency, command)) return null; // a newer round posted here, so there is nothing to report
        Diff diff = null;
        if (part == null || part.receipt.pages == null) {
            new ReviewBase(idempotency, diffSource, ReviewBase.Target.of(command.reviewId(), pr)).remember(command.commit());
            diff = diffSource.fetchDiff(command.repo(), command.prId(), command.commit());
        }
        if (part != null) {
            IntegrationEvent result = nativeReview(command, part, new Target(commentSink, diff));
            if (result != null) return result;
        }
        return legacy.post(commentSink, command, diff);
    }

    private record Target(CommentSink sink, Diff diff) {}

    private IntegrationEvent nativeReview(PostComments command, ReviewPart part, Target target) {
        CommentSink commentSink = target.sink();
        Diff diff = target.diff();
        NativeReviewPost.Rendering rendering = rendering(command, target);
        NativeReviewPost nativePost = new NativeReviewPost(
                new NativeReviewPost.Ports(idempotency, commentSink, rendering, part, worker.uncertain), command, diff);
        Optional<NativeReviewPost.Outcome> outcome;
        try {
            outcome = nativePost.run();
        } catch (RuntimeException failure) {
            Throwable cause = WorkerFailures.unwrap(failure);
            if (commentSink.reviewLimits().isPresent() && (part.receipt.pages != null || part.receipt.uncertainAnchor != null)
                    && cause instanceof ScmApiException api && api.isContentCreationLimited()) {
                return refused(command, nativePost, cause);
            }
            throw failure;
        }
        return outcome.isEmpty() ? null : advance(command, nativePost, outcome.orElseThrow());
    }

    private NativeReviewPost.Rendering rendering(PostComments command, Target target) {
        CommentSink commentSink = target.sink();
        Diff diff = target.diff();
        ReviewResult review = command.findings();
        LegacyComments.BackoffBudget backoffBudget = new LegacyComments.BackoffBudget(worker.rateLimitBudgetSeconds);
        return new NativeReviewPost.Rendering(
                (unanchored, failed) -> text.renderSummary(review, unanchored, failed, command.commit(), command.suppressedCount())
                        + DeclinedSection.after(command),
                text::renderInline,
                (anchor, body) -> {
                    if (commentSink.reviewLimits().isPresent()) {
                        return commentSink.postInline(command.repo(), command.prId(), command.commit(), anchor, body);
                    }
                    CommentRef ref = legacy.postInlineWithBackoff(commentSink, command, diff, anchor, body, backoffBudget);
                    legacy.pace();
                    return ref;
                });
    }

    private IntegrationEvent advance(PostComments command, NativeReviewPost post, NativeReviewPost.Outcome outcome) {
        ReviewPart part = post.primary();
        CommentSink commentSink = post.sink();
        ReviewPart.Receipt state = part.receipt;
        state.inline.addAll(outcome.inline());
        if (state.pages != null) {
            state.pages.addAll(outcome.overflow());
            if (state.current < state.pages.size()) {
                state.current++;
                state.revision = command.dispatchRevision() + 1;
                java.time.Instant due = postClock.instant().plus(commentSink.reviewLimits().orElseThrow().spacing());
                state.resumeMillis = due.plusNanos(999_999).toEpochMilli();
                part.save();
                return progress(command, state);
            }
        }
        dev.codespire.contract.scm.PostedReview primary = state.accepted;
        CommentsPosted result = new CommentsPosted(command.reviewId(), command.prId(), command.commit(),
                NativeReviewPost.REF_PREFIX + primary.reviewRef(), state.inline, new ReviewThreadActions(idempotency).actOnVerdicts(commentSink, command))
                .withPostedReview(primary.verdict(), primary.reviewRef(), primary.reviewUrl())
                .withLabelFailure(new VerdictLabels(idempotency, commentSink).apply(command))
                .withRunToken(command.runToken()).withDispatchRevision(command.dispatchRevision());
        // Legacy overflow named in the body can still acquire a thread on redelivery.
        if (state.finished) {
            state.result = result;
            part.save();
        }
        return result;
    }

    private void rememberDeadline(ReviewPart.Receipt state) {
        Integer seconds = state.failure.retryAfterSeconds();
        if (seconds != null && seconds > 0) {
            long due = postClock.instant().plusSeconds(seconds).plusNanos(999_999).toEpochMilli();
            state.resumeMillis = Math.max(state.resumeMillis, due);
        }
    }

    private static final class CheckpointFailure extends RuntimeException {
        CheckpointFailure(RuntimeException cause) { super(cause); }
    }

    private ReviewFailed refused(PostComments command, NativeReviewPost post, Throwable cause) {
        ReviewPart part = post.primary();
        Integer seconds = ReviewPostRefused.delay(cause);
        try {
            boolean smaller = post.reduce();
            String reason = "Content creation limited.";
            if (!smaller) reason += " No smaller review submission is available.";
            ReviewPart.Receipt state = part.receipt;
            state.failure = new ReviewFailed(command.reviewId(), command.commit(), "post-comments",
                    reason, smaller, 1).withRunToken(command.runToken())
                    .withDispatchRevision(command.dispatchRevision()).withPostingLimit(true, seconds);
            rememberDeadline(state);
            // A single encrypted write publishes both the resized queue and the replayable failure.
            part.save();
            return state.failure;
        } catch (RuntimeException unavailable) {
            // Never acknowledge a refusal with a generic failure and an unchanged plan.
            throw new CheckpointFailure(unavailable);
        }
    }

    static ReviewFailed postFailure(PostComments command, Throwable cause) {
        if (cause instanceof ReviewPostRefused) {
            return PostFailure.of(command, cause).withDispatchRevision(command.dispatchRevision());
        }
        Integer delay = ReviewPostRefused.delay(cause);
        return new ReviewFailed(command.reviewId(), command.commit(), "post-comments",
                UncertainPost.safeMessage(cause), WorkerFailures.isRetryable(cause), 1,
                WorkerFailures.isCredentialRejected(cause)).withRunToken(command.runToken())
                .withDispatchRevision(command.dispatchRevision()).withPostingLimit(false, delay);
    }

}
