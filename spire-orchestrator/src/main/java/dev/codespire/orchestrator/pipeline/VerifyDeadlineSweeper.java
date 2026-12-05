package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;

/**
 * Posts an API review unverified when its verify call has not answered by the deadline (review quality increment 7c).
 * A lost {@code VerifyFindings} or {@code FindingsVerified} (dead-lettered, or ignored by an older worker) would
 * otherwise leave a paid review reviewing. The claim is a DELETE, so a late answer finds nothing to release and only
 * charges; the post runs under the review's round lock, as a run result arriving off the ordered consumer does.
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
    void postExpired() {
        for (VerifyPendingStore.Expired expired : pending.claimExpired(Instant.now())) {
            String reviewId = expired.generated().reviewId();
            try {
                rounds.holding(reviewId, () -> {
                    saga.acceptVerifyDeadline(expired.run(), expired.generated());
                    return true;
                });
            } catch (RuntimeException e) {
                // The hold is already gone, so this review cannot be swept again: say so where the operator looks.
                LOG.errorf(e, "Could not post %s after its verify deadline; it stays reviewing until it is re-run",
                        reviewId);
            }
        }
    }
}
