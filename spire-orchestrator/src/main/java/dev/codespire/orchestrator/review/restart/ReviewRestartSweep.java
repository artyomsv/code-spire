package dev.codespire.orchestrator.review.restart;

import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Starts the due restarts of failed reviews ({@link FailedReviewRestart}). The due time lives in the database, so a
 * restart of this service resumes it. The settings are read on every pass: with the switch off the scheduled restarts
 * end, and while the settings cannot be read nothing new starts. A claimed restart is looked at either way: a round the
 * aggregate accepted is finished, and one it never accepted obeys the same settings.
 */
@ApplicationScoped
public class ReviewRestartSweep {

    private static final Logger LOG = Logger.getLogger(ReviewRestartSweep.class);

    /** Restarts per sweep; the rest stay due for the next one. */
    static final int BATCH = 20;

    @Inject
    ReviewRestartStore store;

    @Inject
    FailedReviewRestart restart;

    @Inject
    AutomaticRestartSettings settings;

    @Inject
    ReviewProjection projection;

    @Scheduled(every = "${spire.review.restart-sweep-interval:30s}", delayed = "30s",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void sweep() {
        Optional<AutomaticRestart> values = settings.current();
        if (values.filter(now -> !now.failed()).isPresent()) endScheduled();
        boolean mayStart = values.filter(AutomaticRestart::failed).isPresent();
        List<ReviewRestart> due = mayStart ? store.claimDue(BATCH) : store.claimUnfinished(BATCH);
        Consumer<ReviewRestart> start = values.isPresent() ? row -> restart.resume(row, values.orElseThrow())
                : restart::resumeWithoutSettings;
        due.forEach(claimed -> guarded(claimed, start));
    }

    /** The reviews' pages and the bell change with it: these failures wait for a person now. */
    private void endScheduled() {
        try {
            store.endScheduled(EndReason.SWITCHED_OFF).forEach(ended -> projection.touch(ended.reviewId()));
        } catch (RuntimeException failure) {
            LOG.warnf(failure, "The scheduled review restarts could not be ended; the next sweep tries again");
        }
    }

    private static void guarded(ReviewRestart claimed, Consumer<ReviewRestart> start) {
        try {
            start.accept(claimed);
        } catch (RuntimeException failure) {
            // Claimed, so it is due again after its lease: one failure never stops the rest of the batch.
            LOG.warnf(failure, "review %s: its restart could not be finished; it is tried again later",
                    claimed.reviewId());
        }
    }
}
