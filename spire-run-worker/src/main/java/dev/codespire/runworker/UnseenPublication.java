package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import java.time.Instant;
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

    /** When the row is another host's by now, nothing is written. The caller gives the lease back, and that host settles it. */
    void end(RunCommand.PublishWorkRun permit, RunResult result) {
        byte[] sealed = worker.store.encode(result.runId(), "final", result);
        if (!worker.places.endsUnseen(permit, sealed, Instant.now().minusSeconds(worker.staleAfterSeconds))) {
            LOG.infof("run %s: its publisher is not here, and its row names another host by now or is over", result.runId());
        }
    }
}
