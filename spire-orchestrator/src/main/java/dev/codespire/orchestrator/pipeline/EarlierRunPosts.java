package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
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
        if (posted.runToken() == null) {
            return false;
        }
        boolean earlier;
        try {
            earlier = projection.runTokenOf(posted.reviewId()).map(t -> !t.equals(posted.runToken())).orElse(false);
        } catch (RuntimeException unreadable) { // the completion is the safer answer: it was today's behaviour
            LOG.errorf(unreadable, "Could not read the run token of %s -- recording its post", posted.reviewId());
            return false;
        }
        if (earlier) {
            LOG.infof("A post of an earlier run of %s on %s completes no round: a re-run took its place",
                    posted.reviewId(), posted.commit());
        }
        return earlier;
    }
}
