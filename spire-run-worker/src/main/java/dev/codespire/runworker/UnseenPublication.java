package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.jboss.logging.Logger;

/**
 * A publication whose publisher may have pushed and is not here. This host may say that it is gone only when it is not another
 * host's: the row can have got its host while this one looked (artyomsv/code-spire#680).
 */
final class UnseenPublication {

    /** The worker's category, as in {@link HeldPublication}. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;

    UnseenPublication(WorkRunWorker worker) {
        this.worker = worker;
    }

    /**
     * When the row is another host's by now, or names none for a publisher that can be on any, nothing is written and this worker
     * lets go of it: the host that has the publisher settles it. Else each pass looks again until the long time is over. The time
     * comes from the database, as for the list: {@link HeldBuildRows#LONG_AGO} makes an error of this worker's clock 12 times
     * as large. When the database does not answer, the next pass asks again.
     *
     * <p>After a time without any worker the long time is over at once. So a row that names no host is let go of until this worker
     * has been steady for one stale time: the host that has the publisher may start later than this one.
     */
    void end(RunCommand.PublishWorkRun permit, RunResult result) {
        Optional<Instant> stale = worker.leases.staleBefore(Duration.ofSeconds(worker.staleAfterSeconds));
        if (stale.isEmpty()) {
            return;
        }
        if (!isSteady() && namesNoHost(result.runId())) {
            worker.leases.disown(result.runId()); // The lease goes back anyway. In this worker's name it would hold up its drain.
            return;
        }
        byte[] sealed = worker.store.encode(result.runId(), "final", result);
        if (!worker.places.endsUnseen(permit, sealed, stale.orElseThrow())) {
            worker.leases.disown(result.runId());
            LOG.debugf("run %s: its publisher is not here, and its row does not say that it was", result.runId());
        }
    }

    private boolean isSteady() {
        return worker.liveness.isSteadyFor(Duration.ofSeconds(worker.staleAfterSeconds));
    }

    private boolean namesNoHost(String runId) {
        return worker.store.find(runId).filter(held -> held.publishedOn() == null).isPresent();
    }
}
