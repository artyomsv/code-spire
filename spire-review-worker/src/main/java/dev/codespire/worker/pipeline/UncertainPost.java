package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.worker.adapters.LlmTimeoutBudget;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Settles the post of a review that the forge did not confirm (artyomsv/code-spire#727): the answer was lost, so the
 * review may be on the pull request. It looks a few times, because the forge may still be saving it, and answers the
 * review it found. A look that fails says nothing about the review, so it is never read as "not there".
 */
final class UncertainPost {

    private static final Logger LOG = Logger.getLogger(UncertainPost.class);

    static final int LOOKS = 3;
    private static final int REQUEST_TIMEOUT = 408;

    /** One look-up by the run marker, and whether what it found has every thread. */
    record Search(String reviewId, Supplier<Optional<PostedReview>> look, Predicate<PostedReview> complete) {
    }

    private final long firstWaitMs;
    private final LongSupplier nanoTime;

    /** @param firstWaitMs the wait before the first look; each next one is twice as long. 0 waits never (tests) */
    UncertainPost(long firstWaitMs) {
        this(firstWaitMs, System::nanoTime);
    }

    /** @param nanoTime the clock the limit on the looks is read from (tests) */
    UncertainPost(long firstWaitMs, LongSupplier nanoTime) {
        this.firstWaitMs = firstWaitMs;
        this.nanoTime = nanoTime;
    }

    /**
     * Whether the forge may have saved the review although its post failed: no answer (I/O, a timeout), a server error,
     * or an accepted post whose answer could not be used. Any other status is the forge's refusal.
     */
    static boolean mayBeSaved(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ScmApiException api) {
                return api.status() >= 500 || api.status() == REQUEST_TIMEOUT || api.status() / 100 == 2;
            }
            if (t instanceof IOException || t instanceof UncheckedIOException || t instanceof TimeoutException) {
                return true;
            }
        }
        return false;
    }

    /**
     * The review the forge holds. A found one that still lacks threads is looked at again, and taken as it is after the
     * last look. A look whose wait would end after the limit is not made, so none starts after it.
     *
     * @throws RuntimeException {@code failure} itself when the forge answered that it holds none; a retryable failure
     *                          that says the review may be there when the last look could not be read
     */
    PostedReview settle(RuntimeException failure, Search search) {
        LOG.infof("review %s: the forge did not confirm the post (%s) — looking for the review",
                search.reviewId(), failure.getMessage());
        long deadline = nanoTime.getAsLong() + Duration.ofMillis(LlmTimeoutBudget.REVIEW_LOOK_MS).toNanos();
        PostedReview held = null;
        RuntimeException unread = null;
        long waitMs = firstWaitMs;
        for (int look = 1; look <= LOOKS && startsInTime(waitMs, deadline); look++, waitMs *= 2) {
            pause(waitMs, failure);
            try {
                Optional<PostedReview> found = search.look().get();
                unread = null;
                if (found.isPresent()) {
                    held = found.orElseThrow();
                    if (search.complete().test(held)) {
                        break;
                    }
                }
            } catch (RuntimeException e) {
                LOG.warnf(e, "review %s: look %d of %d for the posted review failed", search.reviewId(), look, LOOKS);
                unread = e;
            }
        }
        if (held != null) {
            LOG.infof("review %s: found the unconfirmed review %s", search.reviewId(), held.reviewRef());
            return held;
        }
        if (unread == null) {
            throw failure;
        }
        UncheckedIOException unknown = new UncheckedIOException("The review may already be on the pull request: its post"
                + " was not confirmed (" + failure.getMessage() + "), and the forge could not be read to check",
                new IOException(failure.getMessage(), failure));
        unknown.addSuppressed(unread);
        throw unknown;
    }

    private boolean startsInTime(long waitMs, long deadline) {
        return deadline - nanoTime.getAsLong() > Duration.ofMillis(waitMs).toNanos();
    }

    private static void pause(long waitMs, RuntimeException failure) {
        if (waitMs <= 0) {
            return;
        }
        try {
            Thread.sleep(waitMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure; // the worker stops: the next delivery looks before it posts
        }
    }
}
