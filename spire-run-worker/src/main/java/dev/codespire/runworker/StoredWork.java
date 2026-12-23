package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import java.util.Optional;
import org.jboss.logging.Logger;

/** What {@link WorkRunWorker} does for a build in a build store: at its result, at its permit, and in each recovery. */
final class StoredWork {
    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    /** The broker may refuse a report. Without it the orchestrator hears nothing and the permit ends the item. */
    private static final int REPORT_TRIES = 3;

    private final WorkRunWorker worker;

    StoredWork(WorkRunWorker worker) {
        this.worker = worker;
    }

    /** The place of a ready build. Its row decides: a store counts only once it confirmed the object. */
    RunResult placed(RunResult result) {
        if (!(result instanceof RunResult.RunWorkReady ready)) {
            return result;
        }
        Optional<HeldObject> stored = worker.stored.confirmed(ready.runId());
        return stored.isEmpty() ? ready : ready.withHeldIn(HeldIn.store(stored.orElseThrow().storeId()));
    }

    /**
     * Whether the store that has this build gives no answer. Then nothing is claimed and nothing is cancelled: the
     * orchestrator is told, and sends a new permit later. An object that is gone is no such case: the publisher reports it.
     */
    boolean isUnanswered(RunCommand.PublishWorkRun request) {
        Optional<WorkRunStore.Held> held = worker.store.find(request.runId());
        // A repeated permit of a build that is being published, or was, is the claim's to refuse.
        if (held.isEmpty() || !"ready".equals(held.orElseThrow().state())
                || worker.stored.ask(request.runId()) != StoreAnswer.NO_ANSWER) {
            return false;
        }
        LOG.warnf("run %s: the build store that has it gives no answer; its publication waits", request.runId());
        RunWorkStoreUnavailable waits = new RunWorkStoreUnavailable(request.runId(), request.permit().deliveryAttemptId(),
                request.permit().issuedAt());
        for (int tried = 0; tried < REPORT_TRIES && !worker.results.report(waits); tried++) {
            LOG.debugf("run %s: that report was refused by the broker", request.runId());
        }
        return true;
    }

    /** Removes from the disk what the store has. A worker that died between the two leaves it to this pass. */
    void dropFromDisk(PublicationRuntime publication) {
        for (String id : worker.stored.owedDrops()) {
            if (!worker.enterAlone(id)) {
                continue; // Somebody reads or publishes it now; the next pass looks again.
            }
            try {
                Optional<WorkRunStore.Held> held = worker.store.find(id);
                if (held.isPresent() && publication.dropKeptWork(worker.unitOf(id),
                        new PublicationKey(held.orElseThrow().execution().work().publicationKey()))) {
                    worker.stored.dropped(id);
                }
            } catch (RuntimeException failure) {
                LOG.warnf("run %s: its work is in the build store and still on the disk (%s); the next pass tries again",
                        id, failure.getClass().getSimpleName());
            } finally {
                worker.leave(id);
            }
        }
    }
}
