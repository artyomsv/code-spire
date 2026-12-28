package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import org.jboss.logging.Logger;

/**
 * A post of an earlier run on the same head (round-aware re-review slice 4): a forced re-run replaced the run token after
 * that run's post was sent. The aggregate guards a completion by commit only, so the late post would complete the new
 * run and count as a round after a Re-run as full review, which would then review only the delta. Its comments were
 * posted and are kept; it completes nothing. An older worker sends no token, and an unreadable token is no answer:
 * both keep today's behaviour.
 */
final class EarlierRunPosts {

    private static final Logger LOG = Logger.getLogger(EarlierRunPosts.class);

    private EarlierRunPosts() {
    }

    /** Whether {@code posted} belongs to an earlier run than the review's current one; said in the log when it does. */
    static boolean isEarlier(ReviewProjection projection, CommentsPosted posted) {
        boolean earlier = isReplaced(projection, posted.reviewId(), posted.runToken());
        if (earlier) {
            LOG.infof("A post of an earlier run of %s on %s completes no round: a re-run took its place",
                    posted.reviewId(), posted.commit());
        }
        return earlier;
    }

    /**
     * Whether a posting that failed belongs to an earlier run (artyomsv/code-spire#721). An automatic restart reviews the
     * same head, so a refusal delivered again would end the new round and pay for one more.
     */
    static boolean isEarlier(ReviewProjection projection, ReviewFailed failed) {
        boolean earlier = isReplaced(projection, failed.reviewId(), failed.runToken());
        if (earlier) {
            LOG.infof("A failed post of an earlier run of %s on %s is dropped: a later run took its place",
                    failed.reviewId(), failed.commit());
        }
        return earlier;
    }

    private static boolean isReplaced(ReviewProjection projection, String reviewId, String runToken) {
        if (runToken == null) {
            return false;
        }
        try {
            return projection.runTokenOf(reviewId).map(t -> !t.equals(runToken)).orElse(false);
        } catch (RuntimeException unreadable) { // the result is recorded: it was the behaviour before the token
            LOG.errorf(unreadable, "Could not read the run token of %s -- recording its result", reviewId);
            return false;
        }
    }
}
