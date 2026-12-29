package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import org.jboss.logging.Logger;

/**
 * A post of an earlier run on the same head (round-aware re-review slice 4): a forced re-run replaced the run token after
 * that run's post was sent. The aggregate guards a completion by commit only, so the late post would complete the new
 * run and count as a round after a Re-run as full review, which would then review only the delta. Its comments were
 * posted and are kept; it completes nothing. The same holds while the header is behind its review: the process stopped
 * after it stored the new round, and the row still has the earlier run's token (artyomsv/code-spire#783). An older worker
 * sends no token, and an unreadable token is no answer: both keep today's behaviour.
 */
final class EarlierRunPosts {

    private static final Logger LOG = Logger.getLogger(EarlierRunPosts.class);

    private EarlierRunPosts() {
    }

    /**
     * Runs {@code step}, which completes the round, unless {@code posted} belongs to an earlier run. The caller holds the
     * round lock, or a re-run could start between the check and the step.
     */
    static void unlessEarlier(ReviewProjection projection, CommentsPosted posted, Runnable step) {
        if (isReplaced(projection, posted.reviewId(), posted.runToken())) {
            LOG.infof("A post of an earlier run of %s on %s completes no round: a re-run took its place",
                    posted.reviewId(), posted.commit());
            return;
        }
        step.run();
    }

    /**
     * Runs {@code step} unless the posting that failed belongs to an earlier run (artyomsv/code-spire#721). An automatic
     * restart reviews the same head, so a refusal delivered again would end the new round and pay for one more. The caller
     * holds the round lock, or a re-run could start between the check and the step.
     */
    static void unlessEarlier(ReviewProjection projection, ReviewFailed failed, Runnable step) {
        if (isReplaced(projection, failed.reviewId(), failed.runToken())) {
            LOG.infof("A failed post of an earlier run of %s on %s is dropped: a later run took its place",
                    failed.reviewId(), failed.commit());
            return;
        }
        step.run();
    }

    private static boolean isReplaced(ReviewProjection projection, String reviewId, String runToken) {
        if (runToken == null) {
            return false;
        }
        try {
            return projection.headerIsBehind(reviewId)
                    || projection.runTokenOf(reviewId).map(t -> !t.equals(runToken)).orElse(false);
        } catch (RuntimeException unreadable) { // the result is recorded: it was the behaviour before the token
            LOG.errorf(unreadable, "Could not read the current run of %s -- recording its result", reviewId);
            return false;
        }
    }
}
