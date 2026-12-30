package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.CommentSink.ReviewThreadsUnread;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.worker.adapters.LlmTimeoutBudget;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Settles a review that the forge did not confirm, or confirmed without its threads (artyomsv/code-spire#727). It looks a
 * few times, because the forge may still be saving it, and answers the review it found. A look that fails says nothing
 * about the review, so it is never read as "not there", and it never takes back a review that is known to be there.
 *
 * <p>What it logs, and a failure it makes, never holds a forge message: that can quote a part of the forge's answer.
 */
final class UncertainPost {

    private static final Logger LOG = Logger.getLogger(UncertainPost.class);

    static final int LOOKS = 3;
    private static final long FIRST_WAIT_MS = 2_000;
    private static final int REQUEST_TIMEOUT = 408;

    /** One look-up by the run marker, and the comments the review was sent with. */
    record Search(String reviewId, List<InlineComment> comments, Supplier<Optional<PostedReview>> look) {
    }

    private final long firstWaitMs;
    private final LongSupplier nanoTime;

    UncertainPost() {
        this(FIRST_WAIT_MS, System::nanoTime);
    }

    /**
     * For tests.
     *
     * @param firstWaitMs the wait before the first look; each next one is twice as long. 0 waits never
     * @param nanoTime    the clock the limit on the looks is read from
     */
    UncertainPost(long firstWaitMs, LongSupplier nanoTime) {
        this.firstWaitMs = firstWaitMs;
        this.nanoTime = nanoTime;
    }

    /** A failed connection during thread read-back says nothing about the preceding write. */
    static boolean failedToConnect(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ReviewThreadsUnread || t instanceof ScmApiException
                    || t instanceof dev.codespire.contract.port.CommentSink.LookupIncomplete) return false;
            if (t instanceof ConnectException || t instanceof UnknownHostException
                    || t instanceof NoRouteToHostException || t instanceof HttpConnectTimeoutException) return true;
        }
        return false;
    }

    /**
     * Whether the forge may have saved the review although its post failed: no answer (I/O, a timeout), a server error,
     * or an accepted post whose answer could not be used. Any other status is the forge's refusal.
     */
    static boolean mayBeSaved(Throwable failure) {
        if (failedToConnect(failure)) return false;
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ReviewThreadsUnread || t instanceof dev.codespire.contract.port.CommentSink.LookupIncomplete) {
                return true;
            }
            if (t instanceof ScmApiException api) {
                return api.status() >= 500 || api.status() == REQUEST_TIMEOUT || api.status() / 100 == 2;
            }
            if (t instanceof IOException || t instanceof UncheckedIOException || t instanceof TimeoutException) {
                return true;
            }
        }
        return false;
    }

    /** Whether each comment has a known thread. */
    private static boolean whole(PostedReview review, List<InlineComment> comments) {
        return comments.stream().allMatch(comment -> review.inlineThreads().containsKey(comment.anchor().anchorKey()));
    }

    /** @throws ReviewThreadsUnread when the forge does not list all comments of its review yet */
    static void requireThreads(PostedReview review, List<InlineComment> comments) {
        if (!whole(review, comments)) {
            throw new ReviewThreadsUnread(review, null);
        }
    }

    /**
     * A failed call to the forge as {@code what} and its {@link #reason}, for the caller to throw. A lasting refusal stays
     * one, and a fault that is not the forge's stays as it is. Anything else may pass, a timeout with HTTP 408 too, so it
     * is retryable: the next try looks before it posts.
     */
    static RuntimeException quoteless(String what, RuntimeException failure) {
        String message = what + " (" + reason(failure) + ")";
        for (Throwable t = WorkerFailures.unwrap(failure); t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ScmApiException api && api.isLastingRefusal()) {
                return new Refused(api, message);
            }
            if (t instanceof ScmApiException || t instanceof IOException || t instanceof UncheckedIOException) {
                return retryable(message);
            }
        }
        return failure;
    }

    private static RuntimeException retryable(String message) {
        return new Retryable(message);
    }

    private static final class Retryable extends UncheckedIOException {
        Retryable(String message) {
            super(message, new IOException(message));
        }
    }

    /** A provider message can quote source. Retain the failing stack without its message or cause. */
    static Throwable diagnostic(Throwable failure) {
        RuntimeException safe = new RuntimeException(failure.getClass().getName());
        safe.setStackTrace(failure.getStackTrace());
        return safe;
    }

    static boolean limited(Throwable failure) {
        for (Throwable t = failure; t != null && t.getCause() != t; t = t.getCause()) {
            if (t instanceof ScmApiException api && api.isRateLimited()) return true;
        }
        return false;
    }

    static String safeMessage(Throwable failure) {
        if (failure instanceof Retryable || failure instanceof Refused) return failure.getMessage();
        if (failure instanceof ScmApiException api) return "Review posting failed (HTTP " + api.status() + ")";
        return "Review posting failed.";
    }

    /** A lasting refusal, classified as the forge's own failure. That one is not its cause: a log prints it. */
    private static final class Refused extends RuntimeException implements ScmApiException {

        private final int status;
        private final boolean unauthorized;

        Refused(ScmApiException refusal, String message) {
            super(message);
            this.status = refusal.status();
            this.unauthorized = refusal.isUnauthorized();
        }

        @Override
        public int status() {
            return status;
        }

        @Override
        public boolean isUnauthorized() {
            return unauthorized;
        }
    }

    /**
     * The review the forge holds. A known one that still lacks threads is looked at again, and taken as it is after the
     * last look. No look starts after {@link LlmTimeoutBudget#REVIEW_LOOK_MS}.
     *
     * @throws RuntimeException a retryable failure when no look found it: the next try looks before it posts
     */
    PostedReview settle(RuntimeException failure, Search search) {
        LOG.infof("review %s: the forge did not confirm the review with its threads (%s) — looking for it",
                search.reviewId(), reason(failure));
        if (limited(failure)) throw failure;
        long deadline = nanoTime.getAsLong() + Duration.ofMillis(LlmTimeoutBudget.REVIEW_LOOK_MS).toNanos();
        Looks looks = new Looks(search, failure);
        long waitMs = firstWaitMs;
        for (int look = 1; look <= LOOKS && waited(waitMs, deadline); look++, waitMs *= 2) {
            looks.look(look);
            if (looks.whole()) {
                break;
            }
        }
        return looks.held(failure);
    }

    /** Waits before a look; false when the look would start after the deadline or the worker stops. */
    private boolean waited(long waitMs, long deadline) {
        if (!startsInTime(waitMs, deadline)) {
            return false;
        }
        if (waitMs <= 0) {
            return true;
        }
        try {
            Thread.sleep(waitMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false; // the worker stops: the next delivery looks before it posts
        }
        return startsInTime(0, deadline); // the thread may wake up late
    }

    private boolean startsInTime(long waitMs, long deadline) {
        return deadline - nanoTime.getAsLong() > Duration.ofMillis(waitMs).toNanos();
    }

    /** The kind of a failure and the forge's status, never its message. */
    static String reason(RuntimeException failure) {
        return failure instanceof UncheckedIOException io && io.getCause() != null
                ? io.getCause().getClass().getSimpleName() : LabelFailureReason.of(failure);
    }

    /** What the looks of one search have learned. */
    private static final class Looks {

        private final Search search;
        private PostedReview held;
        private RuntimeException unread;

        Looks(Search search, RuntimeException failure) {
            this.search = search;
            if (WorkerFailures.unwrap(failure) instanceof ReviewThreadsUnread confirmed) {
                held = confirmed.review();
            }
        }

        void look(int number) {
            try {
                search.look().get().ifPresent(this::keep);
                unread = null;
            } catch (RuntimeException e) {
                if (e instanceof ReviewThreadsUnread confirmed) {
                    keep(confirmed.review());
                }
                if (limited(e)) {
                    if (held != null) throw new ReviewThreadsUnread(held, e);
                    throw e;
                }
                unread = e;
                LOG.warnf("review %s: look %d of %d for the posted review failed: %s", search.reviewId(), number, LOOKS,
                        reason(e));
            }
        }

        private void keep(PostedReview found) {
            if (held == null || (held.reviewRef().equals(found.reviewRef())
                    && found.inlineThreads().size() >= held.inlineThreads().size())) {
                held = found;
            }
        }

        /** Whether the review is known with a thread for each of its comments. */
        boolean whole() {
            return held != null && UncertainPost.whole(held, search.comments());
        }

        PostedReview held(RuntimeException failure) {
            if (held != null) {
                LOG.infof("review %s: the forge holds the review %s", search.reviewId(), held.reviewRef());
                return held;
            }
            throw retryable(unread == null
                    ? "The forge did not confirm the post of the review (" + reason(failure) + "), and no look found it"
                    : "The review may already be on the pull request: its post was not confirmed (" + reason(failure)
                            + "), and the forge could not be read to check (" + reason(unread) + ")");
        }
    }
}
