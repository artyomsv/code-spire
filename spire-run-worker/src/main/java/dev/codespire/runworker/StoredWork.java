package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.secrets.WithoutText;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/** What {@link WorkRunWorker} does for a build in a build store: at its result, at its permit, and in each recovery. */
final class StoredWork {
    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;

    StoredWork(WorkRunWorker worker) {
        this.worker = worker;
    }

    /**
     * The place of a ready build, and the hosts that can read it there. Its row decides: a store counts only once it confirmed
     * the object. A ready without a bundle has nothing that somebody could read.
     */
    RunResult placed(RunResult result) {
        if (!(result instanceof RunResult.RunWorkReady ready) || ready.empty()) {
            return result;
        }
        HeldIn said = ready.heldIn() == null ? HeldIn.disk(null) : ready.heldIn();
        HeldIn place = worker.stored.confirmed(ready.runId()).map(HeldObject.Place::storeId).map(HeldIn::store).orElse(said);
        return ready.withHeldIn(place.at(worker.host.placeOf(place.kind() == HeldIn.Kind.STORE)));
    }

    /**
     * Whether this permit is not taken, because the store that has the build gives no answer. Then nothing is claimed and
     * nothing is cancelled: the orchestrator is told, and sends a new permit later. An object that is gone is no such case:
     * the publisher reports it. While an arm keeps every disk, this never holds up a delivery.
     */
    boolean isUnanswered(RunCommand.PublishWorkRun request) {
        if (worker.declined.isDeclined(request)) {
            return true; // Its report is sent, or is still owed. The store may answer now, and this permit is taken back.
        }
        Optional<WorkRunStore.Held> held = worker.store.find(request.runId());
        // A repeated permit of a build that is being published, or was, is the claim's to refuse.
        if (held.isEmpty() || !"ready".equals(held.orElseThrow().state()) || !needsTheStore(request.runId())
                || worker.stored.ask(request.runId()) != StoreAnswer.NO_ANSWER || !worker.declined.decline(request)) {
            return false;
        }
        LOG.warnf("run %s: the build store that has it gives no answer; its publication waits", request.runId());
        return true;
    }

    /**
     * Only an arm that frees disks publishes from a store. On every other arm the build is on its disk or it is lost, and a
     * store has nothing to say about that.
     */
    private boolean needsTheStore(String runId) {
        if (!(worker.runtime instanceof PublicationRuntime publication) || !publication.dropsKeptWork()) {
            return false;
        }
        try {
            return !publication.isWholeOnDisk(worker.unitOf(runId));
        } catch (RuntimeCallFailedException unanswered) {
            return true; // The disk may be free already.
        }
    }

    /**
     * Removes from the disk what the store has. A worker that died between the two leaves it to this pass, and so does a
     * store that is called over plain {@code http}. The store is asked again first, because the disk is the last other copy.
     * After the first disk that stayed, a store that gives no answer is not asked for its other builds in this pass.
     */
    void dropFromDisk(PublicationRuntime publication) {
        try {
            dropOwed(publication);
        } catch (RuntimeException failure) {
            LOG.warn("the builds that are in a build store could not be read", WithoutText.of(failure));
        }
    }

    private void dropOwed(PublicationRuntime publication) {
        if (!publication.dropsKeptWork()) {
            return; // Else each pass would ask the store about builds whose disk stays whatever it says.
        }
        long began = System.nanoTime();
        Map<UUID, StoreAnswer> answers = new HashMap<>();
        for (String id : worker.stored.owedDrops()) {
            if (worker.registry.isStopping() || System.nanoTime() - began >= worker.stored.passLimit().toNanos()) {
                return; // Each stays owed. The other work of this pass must not wait for many slow reads.
            }
            Optional<UUID> store = worker.stored.confirmed(id).map(HeldObject.Place::storeId);
            boolean isSilent = store.map(answers::get).filter(StoreAnswer.NO_ANSWER::equals).isPresent();
            if (!isSilent && !dropOne(publication, id)) {
                store.ifPresent(asked -> answers.computeIfAbsent(asked, first -> worker.stored.ask(id)));
            }
        }
    }

    /**
     * The same at once for a build whose ready was sent, so that a disk is not kept for the next pass. By then a check, a
     * next step or a permit may use the build: the lock of the build decides. A disk that cannot go now changes nothing.
     */
    void dropNow(RunResult.RunWorkReady ready) {
        boolean isInStore = ready.heldIn() != null && ready.heldIn().kind() == HeldIn.Kind.STORE;
        if (isInStore && !worker.registry.isStopping() && worker.runtime instanceof PublicationRuntime publication
                && publication.dropsKeptWork()) {
            dropOne(publication, ready.runId());
        }
    }

    /** @return whether the disk is gone */
    private boolean dropOne(PublicationRuntime publication, String id) {
        try {
            Optional<WorkRunStore.Held> held = worker.store.find(id);
            if (held.isEmpty() || !worker.stored.mayReplaceTheDisk(id, publication.publishWindow())) {
                return false; // The answer of the store is in the log already. Waiting for the end of a link is no fault.
            }
            PublicationKey key = new PublicationKey(held.orElseThrow().execution().work().publicationKey());
            RunHandle unit = worker.unitOf(id);
            // The removal takes every container of the run, also a check of a worker that has the old name of this host.
            return worker.stored.drop(id,
                    () -> !worker.users.isCheckedHere(publication, unit) && publication.dropKeptWork(unit, key));
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: its work is in the build store and still on the disk; the next"
                    + " pass tries again", id);
            return false;
        }
    }
}
