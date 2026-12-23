package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.secrets.WithoutText;
import java.util.Optional;
import org.jboss.logging.Logger;

/** What {@link WorkRunWorker} does for a build in a build store: at its result, at its permit, and in each recovery. */
final class StoredWork {
    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;

    StoredWork(WorkRunWorker worker) {
        this.worker = worker;
    }

    /** The place of a ready build. Its row decides: a store counts only once it confirmed the object. */
    RunResult placed(RunResult result) {
        if (!(result instanceof RunResult.RunWorkReady ready)) {
            return result;
        }
        Optional<HeldObject.Place> stored = worker.stored.confirmed(ready.runId());
        return stored.isEmpty() ? ready : ready.withHeldIn(HeldIn.store(stored.orElseThrow().storeId()));
    }

    /**
     * Whether this permit is not taken, because the store that has the build gives no answer. Then nothing is claimed and
     * nothing is cancelled: the orchestrator is told, and sends a new permit later. An object that is gone is no such case:
     * the publisher reports it.
     */
    boolean isUnanswered(RunCommand.PublishWorkRun request) {
        if (worker.declined.isDeclined(request)) {
            return true; // Its report is sent, or is still owed. The store may answer now, and this permit is taken back.
        }
        Optional<WorkRunStore.Held> held = worker.store.find(request.runId());
        // A repeated permit of a build that is being published, or was, is the claim's to refuse. A build that is still on
        // the disk is published from there, and its store may be down meanwhile.
        if (held.isEmpty() || !"ready".equals(held.orElseThrow().state()) || isOnDisk(request.runId())
                || worker.stored.ask(request.runId()) != StoreAnswer.NO_ANSWER || !worker.declined.decline(request)) {
            return false;
        }
        LOG.warnf("run %s: the build store that has it gives no answer; its publication waits", request.runId());
        return true;
    }

    private boolean isOnDisk(String runId) {
        try {
            return worker.runtime instanceof PublicationRuntime publication
                    && publication.checkpointReadable(worker.unitOf(runId));
        } catch (RuntimeCallFailedException unanswered) {
            return false; // Then the store is asked.
        }
    }

    /**
     * Removes from the disk what the store has. A worker that died between the two leaves it to this pass. The store is
     * asked again first, because the disk is the last other copy.
     */
    void dropFromDisk(PublicationRuntime publication) {
        if (!publication.dropsKeptWork()) {
            return; // Else each pass would ask the store about builds whose disk stays whatever it says.
        }
        for (String id : worker.stored.owedDrops()) {
            try {
                Optional<WorkRunStore.Held> held = worker.store.find(id);
                if (held.isEmpty() || worker.stored.ask(id) != StoreAnswer.THERE) {
                    LOG.warnf("run %s: the build store does not say that it has this build, so the disk stays", id);
                    continue;
                }
                PublicationKey key = new PublicationKey(held.orElseThrow().execution().work().publicationKey());
                RunHandle unit = worker.unitOf(id);
                worker.stored.drop(id, () -> publication.dropKeptWork(unit, key));
            } catch (RuntimeException failure) {
                LOG.warnf(WithoutText.of(failure), "run %s: its work is in the build store and still on the disk; the next"
                        + " pass tries again", id);
            }
        }
    }
}
