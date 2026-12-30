package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.diff.Anchors;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One-by-one posting for sinks without a native review. */
final class LegacyComments {
    private static final Logger LOG = Logger.getLogger(ReviewWorker.class);
    private final ReviewWorker worker;
    private final CommentIdempotencyStore idempotency;
    private final ReviewText text = new ReviewText();

    LegacyComments(ReviewWorker worker) {
        this.worker = worker;
        idempotency = worker.idempotency;
    }

    CommentsPosted post(CommentSink commentSink, PostComments command, Diff diff) {
        ReviewResult review = command.findings();
        BackoffBudget backoffBudget = new BackoffBudget(worker.rateLimitBudgetSeconds);
        Map<String, String> previouslyPosted = idempotency.postedFor(command.reviewId(), ClaimSpace.of(command));
        List<CommentsPosted.ThreadOutcome> outcomes = new ReviewThreadActions(idempotency).actOnVerdicts(commentSink, command);
        List<CommentsPosted.PostedInline> posted = new ArrayList<>();
        List<Finding> unanchored = new ArrayList<>();
        List<Finding> failed = new ArrayList<>();
        for (Finding finding : review.findings()) {
            postOneInline(commentSink, command, diff, finding, posted, unanchored, failed, backoffBudget);
        }

        String summaryThreadRef = postSummary(commentSink, command, review, unanchored, failed);
        if (summaryThreadRef == null) {
            return null; // summary failure already emitted ReviewFailed
        }
        InlineRecovery.recover(previouslyPosted, posted);
        return new CommentsPosted(command.reviewId(), command.prId(), command.commit(),
                summaryThreadRef, posted, outcomes).withRunToken(command.runToken()).withDispatchRevision(command.dispatchRevision());
    }

    private void postOneInline(CommentSink commentSink, PostComments command, Diff diff, Finding finding,
                               List<CommentsPosted.PostedInline> posted, List<Finding> unanchored,
                               List<Finding> failed, BackoffBudget backoffBudget) {
        Optional<InlineAnchor> anchor = Anchors.resolveLine(
                diff.files(), finding.path(), finding.range().startLine(), finding.range().endLine());
        if (anchor.isEmpty()) {
            unanchored.add(finding);
            return;
        }
        String key = anchor.get().anchorKey();
        switch (idempotency.claim(command.reviewId(), ClaimSpace.of(command), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted already -> {
                LOG.debugf("Skipping already-posted inline %s for %s", key, command.reviewId());
                posted.add(new CommentsPosted.PostedInline(already.postedRef(),
                        finding.path(), finding.range().startLine()));
            }
            case CommentIdempotencyStore.Claim.Post ignored -> {
                try {
                    CommentRef ref = postInlineWithBackoff(commentSink, command, diff, anchor.get(),
                            MarkdownHtmlEscape.outsideCode(text.renderInline(finding)), backoffBudget);
                    // Both ids: the comment identifies what was posted, the thread identifies where a
                    // reply will land. GitLab's discussion id differs from its note id, and ownership is
                    // keyed by the thread — recording only the comment left the bot unable to recognize
                    // its own thread.
                    // The THREAD is what gets recorded — the id a human's reply arrives under, and the only
                    // thing the core does with a posted finding. What that id IS stays the adapter's
                    // business: a comment id on GitHub and Bitbucket, a discussion id on GitLab.
                    idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), key, ref.thread().value());
                    posted.add(new CommentsPosted.PostedInline(ref.thread().value(),
                            finding.path(), finding.range().startLine()));
                    pace();
                } catch (RuntimeException e) {
                    // Per-finding isolation: one failure never aborts the batch.
                    // The NULL claim row stays reclaimable for a retry.
                    LOG.warnf(WorkerFailures.unwrap(e), "Inline post failed for %s at %s", command.reviewId(), key);
                    failed.add(finding);
                }
            }
        }
    }

    private static final int MAX_INLINE_ATTEMPTS = 3;

    /**
     * Shared, mutable per-message backoff ceiling (Fix 1): one instance is created per
     * {@code postComments} call and threaded through every finding's retry loop, so the TOTAL
     * sleep across the whole batch is bounded — not just each finding's own attempts.
     */
    static final class BackoffBudget {

        private long remainingSeconds;

        BackoffBudget(long totalSeconds) {
            this.remainingSeconds = totalSeconds;
        }

        boolean isExhausted() {
            return remainingSeconds <= 0;
        }

        long remainingSeconds() {
            return remainingSeconds;
        }

        void spend(long seconds) {
            remainingSeconds -= seconds;
        }
    }

    /**
     * GitHub secondary rate limits hit bursty comment creation; honor Retry-After with a
     * bounded in-loop retry instead of dropping the finding. Non-rate-limit failures keep
     * the existing fail-fast per-finding isolation. The shared {@code budget} bounds the TOTAL
     * sleep across every finding in the message — once exhausted, this finding gives up
     * immediately (no sleep) and folds into the summary failed-list like an attempt exhaustion.
     */
    CommentRef postInlineWithBackoff(CommentSink sink, PostComments command, Diff diff,
                                             InlineAnchor anchor, String body, BackoffBudget budget) {
        for (int attempt = 1; ; attempt++) {
            try {
                return sink.postInline(command.repo(), command.prId(), diff.headCommit(), anchor, body);
            } catch (RuntimeException e) {
                Throwable cause = WorkerFailures.unwrap(e);
                if (attempt >= MAX_INLINE_ATTEMPTS || !(cause instanceof ScmApiException api)
                        || api.isContentCreationLimited() || !api.isRateLimited()) {
                    throw e;
                }
                if (budget.isExhausted()) {
                    LOG.infof("Rate-limit backoff budget exhausted posting inline (%s) — giving up without sleeping",
                            api.status());
                    throw e;
                }
                sleepAndSpendBudget(api, attempt, budget);
            }
        }
    }

    /** Computes the bounded sleep (single-retry cap AND remaining message budget), sleeps, then
     *  debits the budget by exactly what was slept. */
    private void sleepAndSpendBudget(ScmApiException api, int attempt, BackoffBudget budget) {
        long waitSeconds = api.retryAfterSeconds() != null ? api.retryAfterSeconds() : (1L << attempt);
        long cappedSeconds = Math.min(waitSeconds, Math.min(worker.rateLimitRetryCapSeconds, budget.remainingSeconds()));
        long sleepSeconds = Math.max(0, cappedSeconds);
        sleepSeconds(sleepSeconds);
        budget.spend(sleepSeconds);
        LOG.infof("Rate limited posting inline (%s) — retry %d/%d",
                api.status(), attempt + 1, MAX_INLINE_ATTEMPTS);
    }

    private void sleepSeconds(long seconds) {
        try {
            Thread.sleep(seconds * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during rate-limit backoff", e);
        }
    }

    /** Fixed pacing delay after a successful inline post; 0 disables it (tests). */
    void pace() {
        if (worker.inlinePostThrottleMs <= 0) {
            return;
        }
        try {
            Thread.sleep(worker.inlinePostThrottleMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @return the summary THREAD ref, or null when posting it failed (ReviewFailed emitted). */
    private String postSummary(CommentSink commentSink, PostComments command, ReviewResult review,
                               List<Finding> unanchored, List<Finding> failed) {
        return switch (idempotency.claim(command.reviewId(), ClaimSpace.of(command), ReviewWorker.SUMMARY_KEY)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted already -> {
                LOG.debugf("Skipping already-posted summary for %s", command.reviewId());
                yield already.postedRef();
            }
            case CommentIdempotencyStore.Claim.Post ignored -> {
                try {
                    String body = text.renderSummary(review, unanchored, failed, command.commit(), command.suppressedCount())
                            + DeclinedSection.after(command);
                    CommentRef summary = updateOrPost(commentSink, command, body);
                    // The THREAD, matching what inline slots record: it is what core needs as the
                    // conversation key AND what updateComment rewrites next round. Recording the
                    // comment id instead left core casting a comment id to a ThreadRef — the same
                    // "a comment is its own thread root" assumption that broke inline replies.
                    idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), ReviewWorker.SUMMARY_KEY,
                            summary.thread().value());
                    yield summary.thread().value();
                } catch (RuntimeException e) {
                    Throwable cause = WorkerFailures.unwrap(e);
                    LOG.warnf(UncertainPost.diagnostic(e), "Summary post failed for %s", command.reviewId());
                    worker.results.emit(ReviewDelivery.postFailure(command, cause));
                    yield null;
                }
            }
        };
    }

    /** Update the prior summary in place on a follow-up review; only a 404 (the human deleted it)
     *  falls back to a fresh post — every other failure (lost permission, transient error)
     *  rethrows so it classifies through the normal summary failure path instead of risking a
     *  doomed second post. */
    private CommentRef updateOrPost(CommentSink sink, PostComments command, String body) {
        if (command.priorSummaryRef() != null) {
            try {
                return sink.updateComment(command.repo(), command.prId(),
                        new ThreadRef(command.priorSummaryRef()), body);
            } catch (RuntimeException e) {
                if (!(WorkerFailures.unwrap(e) instanceof ScmApiException api) || !api.isNotFound()) {
                    throw e;   // permission/transient failures classify upstream; don't double-post
                }
                LOG.infof("summary %s is gone (404) — posting fresh", command.priorSummaryRef());
            }
        }
        return sink.postSummary(command.repo(), command.prId(), body);
    }

    // --- rendering (model output sanitized: raw HTML escaped, SECURITY.md) ---

}
