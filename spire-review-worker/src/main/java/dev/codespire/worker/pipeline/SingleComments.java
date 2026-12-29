package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.worker.adapters.LlmTimeoutBudget;
import dev.codespire.worker.pipeline.NativeReviewPost.InlinePoster;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Posts the comments of one review one by one, with a limit on the time, because the command must be acknowledged. One
 * failure never stops the others: the claim stays free for a next try, and the body of the review names the finding.
 */
final class SingleComments {

    private static final Logger LOG = Logger.getLogger(SingleComments.class);

    private final String reviewId;
    private final InlinePoster poster;
    private final LongSupplier nanoTime;
    private Long startedAt;

    SingleComments(String reviewId, InlinePoster poster, LongSupplier nanoTime) {
        this.reviewId = reviewId;
        this.poster = poster;
        this.nanoTime = nanoTime;
    }

    /** @return the comment's thread, or null when it was not posted */
    String post(InlineAnchor anchor, String bodyMd) {
        if (!isInTime()) {
            LOG.warnf("review %s: no time left to post the comment at %s", reviewId, anchor.anchorKey());
            return null;
        }
        try {
            return poster.post(anchor, bodyMd).thread().value();
        } catch (RuntimeException e) {
            LOG.warnf("Inline post failed for %s at %s: %s", reviewId, anchor.anchorKey(), UncertainPost.reason(e));
            return null;
        }
    }

    /** The time runs from the first comment. */
    private boolean isInTime() {
        long now = nanoTime.getAsLong();
        if (startedAt == null) {
            startedAt = now;
        }
        return now - startedAt <= Duration.ofMillis(LlmTimeoutBudget.ONE_BY_ONE_MS).toNanos();
    }
}
