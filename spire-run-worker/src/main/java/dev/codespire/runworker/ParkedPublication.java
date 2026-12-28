package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.*;
import org.jboss.logging.Logger;

record ParkedPublication(WorkRunWorker worker) {
    private static final Logger LOG = Logger.getLogger(ParkedPublication.class);

    void check(WorkRunStore.Held held, PublicationRuntime publication) {
        worker.store.inspect(held, current -> {
            var binding = new PublicationKey(current.execution().work().publicationKey());
            var local = worker.units().local(current.execution().runId());
            if (!available(publication, current.execution().runId(), binding, local)) return ParkedOutbox.Storage.LOST;
            if (!current.parkedChecked()) local.ifPresent(handle -> publication.parkPublication(handle, binding));
            return ParkedOutbox.Storage.RETAINED;
        });
    }

    private boolean available(PublicationRuntime publication, String id, PublicationKey binding,
                              java.util.Optional<RunHandle> local) {
        if (local.filter(handle -> publication.publicationRetained(handle, binding)).isPresent()) return true;
        if (publication.unitOutlivesItsWork()
                && local.filter(handle -> publication.publicationBound(handle, binding)).isEmpty()) return false;
        return switch (worker.stored.ask(id)) {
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
            var binding = new PublicationKey(parked.work().publicationKey());
            return worker.runtime instanceof PublicationRuntime publication
                    && available(publication, parked.runId(), binding, worker.units().local(parked.runId()));
        } catch (RuntimeException failure) {
            LOG.warnf(SafeFailure.of(failure), "run %s: parked storage check deferred (%s)", parked.runId(), failure.getClass().getSimpleName());
            return false;
        }
    }

}
