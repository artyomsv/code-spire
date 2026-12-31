package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.runworker.RepairPublication.Operation;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.PublisherImages;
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
    private WorkRunStore.Held candidate;
    private StoreAnswer answer = StoreAnswer.ON_DISK;
    private boolean inspectedImage;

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

    /** Remember the store answer for just this try. Never issue a link or choose a publication place here. */
    boolean isUnanswered(RunCommand.PublishWorkRun request) {
        answer = StoreAnswer.ON_DISK;
        inspectedImage = false;
        if (worker.declined.isDeclined(request)) {
            return true;
        }
        candidate = worker.store.find(request.runId()).filter(row -> "ready".equals(row.state())).orElse(null);
        if (candidate == null || !needsTheStore(request.runId())) {
            return false;
        }
        answer = worker.stored.ask(request.runId());
        if (answer != StoreAnswer.NO_ANSWER || !worker.declined.decline(request)) {
            return false;
        }
        LOG.warnf("run %s: the build store that has it gives no answer; its publication waits", request.runId());
        return true;
    }

    HeldPublish.StoredImage imagePolicy() {
        // A drop can win while the build is still ready. Only the claim keeps the disk in place.
        boolean stillOnDisk = candidate != null && answer == StoreAnswer.ON_DISK
                && (!(worker.runtime instanceof PublisherImages) || !needsTheStore(candidate.execution().runId()));
        return stillOnDisk || answer == StoreAnswer.MISSING
                ? HeldPublish.StoredImage.ALLOW_PULL : HeldPublish.StoredImage.LOCAL_ONLY;
    }

    /** Only after clearing returned publishers. A lost decline race also ends this copy of the command. */
    boolean mayClaim(RunCommand.PublishWorkRun request, RunHandle handle) {
        if (answer != StoreAnswer.THERE || request.permit().reviewFix()
                || !(worker.runtime instanceof PublisherImages images)) {
            return true;
        }
        if (!WorkPublicationClaims.isFor(candidate, request.permit()) || worker.cancelled(request.runId())
                || worker.store.revoked(candidate.execution())) {
            return false;
        }
        PublicationRuntime arm = (PublicationRuntime) worker.runtime;
        if (!arm.publisherGone(handle, request.permit().deliveryAttemptId())) {
            return true; // An existing container must be observed, even without its image tag.
        }
        String image = candidate.unit().publisher().image();
        return switch (worker.pulls.inspect(images, request, image)) {
            case INSPECTION_FAILED -> throw new RuntimeCallFailedException("Cannot inspect the publisher image");
            case PRESENT, FAILED -> {
                inspectedImage = true;
                yield true;
            }
            case DECLINE -> {
                if (!worker.registry.isStopping()) {
                    worker.pulls.decline(images, request, image);
                }
                yield false;
            }
        };
    }

    boolean matches(RunCommand.PublishWorkRun request, WorkRunStore.Held held) {
        return answer != StoreAnswer.THERE || request.permit().reviewFix() || !(worker.runtime instanceof PublisherImages)
                || isCurrentClaim(worker, request, held);
    }

    static boolean isCurrentClaim(WorkRunWorker worker, RunCommand.PublishWorkRun request, WorkRunStore.Held held) {
        return "publishing".equals(held.state()) && request.withStore(null).equals(held.permit())
                && worker.host.id().equals(held.publishedOn());
    }

    boolean endsBeforeStart(WorkRunStore.Held held, RunHandle handle, Operation operation) {
        // Recovery has no in-memory inspection result, including after a lost commit reply.
        boolean recovered = operation == Operation.RECOVERY && worker.runtime instanceof PublisherImages
                && worker.stored.confirmed(held.execution().runId()).isPresent();
        return (inspectedImage || recovered) && new FailedPublisherPull(worker).settle(held, handle);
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
