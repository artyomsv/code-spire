package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublicationRuntime;
import java.time.Instant;
import org.jboss.logging.Logger;

/**
 * A publication whose build is gone from this worker, and whose publisher was never started. Nobody can publish it any more.
 * Without an end its row would stay 'publishing', and the retention, which releases only finished builds, would never remove
 * what is left of it.
 */
final class UnstartedPublication {

    /** The worker's category, as in {@link HeldPublication}. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private static final String OVER = "The build is not here any more, and its permit ended before a publisher was started;"
            + " nothing was pushed";

    private final WorkRunWorker worker;

    private final PublicationRuntime publication;

    UnstartedPublication(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    /**
     * Only on an arm whose publishers have their mark in the row. The mark is written before a start, and only while the row
     * is 'publishing', so of this end and a start one happens. An unread start is never ended here.
     */
    void endWhenOver(WorkRunStore.Held held, Instant staleBefore) {
        if (publication.unitOutlivesItsWork() || !held.permit().permit().expiresAt().isBefore(staleBefore)) {
            return;
        }
        RunResult result = PushFacts.of(worker.failures.of(held.execution().execution(), "PUBLISHER_FAILED", OVER)
                .withUsage(held.ready().tokenUsage()).withPayer(held.execution().execution().payer()), false);
        byte[] sealed = worker.store.encode(result.runId(), "final", result);
        if (worker.places.endsUnstarted(held.permit(), sealed, staleBefore)) {
            LOG.warnf("run %s: its build is gone and its permit ended before a publisher was started; its publication is over",
                    result.runId());
        }
    }
}
