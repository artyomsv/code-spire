package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;

/**
 * Finishes a review's separate agents when they do not (review agents, increment 2, Decision 3): a stored answer whose
 * event was lost is replayed, an agent with no answer after the deadline and its replay fails, a retryable failure is sent its second time once due, a {@code MergeFindings} whose lease
 * passed is sent again, and the fan-out of a run that is no longer current is closed. Each fan-out is swept under its
 * review's round lock, as the verify sweep posts, so it never interleaves with an answer or a Re-run.
 */
@ApplicationScoped
public class AgentFanOutSweeper {

    private static final Logger LOG = Logger.getLogger(AgentFanOutSweeper.class);

    @Inject
    AgentFanOutStore fanOut;

    @Inject
    AgentResults results;

    @Inject
    ReviewRoundLock rounds;

    @Scheduled(every = "30s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void sweepDue() {
        sweep(Instant.now());
    }

    /** One sweep at {@code now}; package-private so a test can run it at a chosen time. */
    void sweep(Instant now) {
        for (FanOutKey key : fanOut.keys()) {
            try {
                rounds.holding(key.reviewId(), () -> {
                    results.sweep(key, now);
                    return true;
                });
            } catch (RuntimeException e) {
                // The row stays: what failed (a send, a statement) is tried again on the next sweep.
                LOG.warnf(e, "Could not sweep the agents of %s; the next sweep tries again", key.reviewId());
            }
        }
    }
}
