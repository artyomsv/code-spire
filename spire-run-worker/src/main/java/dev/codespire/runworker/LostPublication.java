package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import java.time.Instant;
import org.jboss.logging.Logger;

/**
 * A publication of another host that gave no sign of life for long (artyomsv/code-spire#680). Nobody else ends it: without an
 * end its row stays 'publishing', the host of the build keeps the volumes, and the store keeps the object. Its publisher
 * cannot be seen from here, so this never looks for one and never starts one. It only writes the end.
 */
final class LostPublication {

    /** The worker's category, as in {@link HeldPublication}. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private static final String NOT_STARTED = "The host that had its permit gives no sign of life, and it had started no"
            + " publisher; nothing was pushed";

    private static final String NOT_KNOWN = "PUBLICATION_UNKNOWN: the publisher may have pushed, and its host gives no sign of"
            + " life";

    /**
     * What the row says about the publisher of a permit.
     *
     * @param mayHavePushed false only when it had no mark. The mark is looked at again when the end is written
     */
    record Claimed(WorkRunStore.Held held, boolean mayHavePushed) {
    }

    private final WorkRunWorker worker;

    LostPublication(WorkRunWorker worker) {
        this.worker = worker;
    }

    /** A row of an older worker names no host, and its arm decided for it when it was listed. */
    boolean isOf(WorkRunStore.Held held) {
        return "publishing".equals(held.state()) && held.publishedOn() != null
                && worker.places.isElsewhere(held.publishedOn());
    }

    /**
     * Of this end and a start only one happens, as in {@link UnstartedPublication}. A thread that comes back on the other host
     * gets a no before it starts a publisher, and it cannot replace the result.
     *
     * @param staleBefore as for the list, which waits longer for another host
     */
    void end(WorkRunStore.Held held, Instant staleBefore) {
        boolean mayHavePushed = worker.places.of(held.permit()).filter(PublicationPlaces.Chosen::isStarted).isPresent();
        RunResult result = resultOf(held, mayHavePushed);
        byte[] sealed = worker.store.encode(result.runId(), "final", result);
        if (worker.places.endsLost(new Claimed(held, mayHavePushed), sealed, staleBefore)) {
            LOG.warnf("run %s: the host %s had its permit and gives no sign of life; its publication is over, and %s",
                    result.runId(), held.publishedOn(), mayHavePushed ? "it may have pushed" : "nothing was pushed");
        }
    }

    private RunResult resultOf(WorkRunStore.Held held, boolean mayHavePushed) {
        return PushFacts.of(worker.failures.of(held.execution().execution(), "PUBLISHER_FAILED",
                                mayHavePushed ? NOT_KNOWN : NOT_STARTED)
                        .withUsage(held.ready().tokenUsage()).withPayer(held.execution().execution().payer()),
                mayHavePushed ? null : Boolean.FALSE);
    }
}
