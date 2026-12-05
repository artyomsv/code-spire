package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;

/**
 * Finishes an API review's post when its verify step did not (review quality increment 7c). An unanswered hold past its
 * deadline is posted unverified; an obligation whose post never completed (a crash, a failed send) is posted again when
 * its lease ends. The row goes only after the post was sent, so nothing between the claim and the send can lose the
 * review. The post runs under the review's round lock, as a run result arriving off the ordered consumer does.
 */
@ApplicationScoped
public class VerifyDeadlineSweeper {

    private static final Logger LOG = Logger.getLogger(VerifyDeadlineSweeper.class);

    @Inject
    VerifyPendingStore pending;

    @Inject
    ResultSaga saga;

    @Inject
    ReviewRoundLock rounds;

    @Scheduled(every = "30s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void postDue() {
        sweep(Instant.now());
    }

    /** One sweep at {@code now}; package-private so a test can run it at a chosen time. */
    void sweep(Instant now) {
        for (VerifyPendingStore.Due due : pending.claimDue(now, now.plusSeconds(ResultSaga.VERIFY_POST_LEASE_SECONDS))) {
            String reviewId = due.post().reviewId();
            try {
                pending.done(reviewId, due.post().commit(), due.run());
                rounds.holding(reviewId, () -> {
                    saga.acceptVerifyPost(due);
                    return true;
                });
                pending.done(reviewId, due.post().commit(), due.run());
            } catch (RuntimeException e) {
                // The row stays: the next sweep after the lease posts it again.
                LOG.warnf(e, "Could not post %s after its verify step; it is posted again when its lease ends",
                        reviewId);
            }
        }
    }
}
