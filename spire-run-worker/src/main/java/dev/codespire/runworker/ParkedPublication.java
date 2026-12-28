package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.*;
import java.util.Optional;
import org.jboss.logging.Logger;

record ParkedPublication(WorkRunWorker worker) {
    private static final Logger LOG = Logger.getLogger(ParkedPublication.class);

    private record Checkpoint(String id, PublicationKey binding, Optional<RunHandle> local) {}

    private Checkpoint checkpoint(String id, String key) {
        return new Checkpoint(id, new PublicationKey(key), worker.units().local(id));
    }

    void check(WorkRunStore.Held held, PublicationRuntime publication) {
        worker.store.inspect(held, current -> {
            Checkpoint build = checkpoint(current.execution().runId(), current.execution().work().publicationKey());
            if (!available(publication, build)) return ParkedOutbox.Storage.LOST;
            if (!current.parkedChecked()) {
                build.local().ifPresent(handle -> publication.parkPublication(handle, build.binding()));
            }
            return ParkedOutbox.Storage.RETAINED;
        });
    }

    private boolean available(PublicationRuntime publication, Checkpoint build) {
        if (build.local().filter(handle -> publication.publicationRetained(handle, build.binding())).isPresent()) return true;
        if (publication.unitOutlivesItsWork()
                && build.local().filter(handle -> publication.publicationBound(handle, build.binding())).isEmpty()) return false;
        return switch (worker.stored.ask(build.id())) {
            case THERE -> true;
            case NO_ANSWER -> throw new IllegalStateException("Storage check unavailable");
            default -> false;
        };
    }

    void flush() {
        report(worker.store.pendingParked());
    }

    private void report(java.util.List<RunResult> pending) {
        for(RunResult result:pending) {
            if (worker.active.contains(result.runId())) continue;
            if (result instanceof dev.codespire.contract.event.RunPublicationParked parked && parked.available() && !stillHeld(parked)) continue;
            if (worker.results.report(result)) worker.store.acknowledged(result);
        }
    }

    /** The worker may have died between a successful storage check and broker acknowledgement.
     * Leave a missing unit for the owning arm's recovery to confirm and report. */
    private boolean stillHeld(dev.codespire.contract.event.RunPublicationParked parked) {
        try {
            return worker.runtime instanceof PublicationRuntime publication
                    && available(publication, checkpoint(parked.runId(), parked.work().publicationKey()));
        } catch (RuntimeException failure) {
            LOG.warnf(SafeFailure.of(failure), "run %s: parked storage check deferred (%s)", parked.runId(), failure.getClass().getSimpleName());
            return false;
        }
    }

}
