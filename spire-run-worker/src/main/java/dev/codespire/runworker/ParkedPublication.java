package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.*;
import org.jboss.logging.Logger;

record ParkedPublication(WorkRunWorker worker) {
    private static final Logger LOG = Logger.getLogger(ParkedPublication.class);

    void check(WorkRunStore.Held held, PublicationRuntime publication) {
        worker.store.inspect(held, current -> {
            var binding = new PublicationKey(current.execution().work().publicationKey());
            var retained = worker.units().local(current.execution().runId())
                    .filter(handle -> publication.publicationRetained(handle, binding));
            if (retained.isEmpty()) {
                return switch (worker.stored.ask(current.execution().runId())) {
                    case THERE -> ParkedOutbox.Storage.RETAINED;
                    case NO_ANSWER -> throw new IllegalStateException("Storage check unavailable");
                    default -> ParkedOutbox.Storage.LOST;
                };
            }
            if (!current.parkedChecked()) publication.park(retained.orElseThrow());
            return ParkedOutbox.Storage.RETAINED;
        });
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
            return worker.runtime instanceof PublicationRuntime publication && worker.units().local(parked.runId())
                    .filter(handle -> publication.publicationRetained(handle, binding)).isPresent()
                    || worker.stored.ask(parked.runId()) == StoreAnswer.THERE;
        } catch (RuntimeException failure) {
            LOG.warnf(SafeFailure.of(failure), "run %s: parked storage check deferred (%s)", parked.runId(), failure.getClass().getSimpleName());
            return false;
        }
    }

}
