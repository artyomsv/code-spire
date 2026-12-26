package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.WithoutText;
import org.jboss.logging.Logger;

/**
 * Removes what is left here of a build that is over, and only then records it. A worker of another host than the one that made
 * the build may have a publisher of it here: it removes that, and leaves the record and the lease to the other one.
 */
final class HeldRemovals {

    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;

    private final PublicationRuntime publication;

    HeldRemovals(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    /** Only a retired build owes a removal with a failed result: every other owed removal is a publication. */
    void owed() {
        for (WorkRunStore.Held held : worker.store.awaitingRelease()) {
            String id = held.execution().runId();
            try {
                if (held.terminal() instanceof RunResult.RunFailed) {
                    retired(id, held.execution().work().publicationKey());
                } else {
                    published(held);
                }
            } catch (RuntimeException failure) {
                LOG.warnf(WithoutText.of(failure), "run %s: published workspace cleanup deferred", id);
            }
        }
    }

    /** What this host made for builds of a store beside the builds themselves. Call it after the reports. */
    void guests() {
        try {
            new GuestUnits(worker, publication).remove();
        } catch (RuntimeException failure) {
            LOG.warn("what this host made for stored builds could not be read", WithoutText.of(failure));
        }
    }

    /**
     * Removes a retired build's workspace, then records it removed: a failure leaves the removal owed. The daemon
     * lists units by their containers, so a teardown that stopped after removing them leaves volumes no unit names;
     * the hold is asked by run id, as {@link #published} does (second review of PR #184, M-3).
     */
    void retired(String id, String publicationKey) {
        if (!worker.users.endChecks(id, HeldBuildUsers.LIMIT) || worker.registry.isStopping()) {
            return; // The removal stays owed.
        }
        RunHandle handle = worker.unitOf(id);
        if (publication.publicationHeld(handle)) {
            if (isLeftToItsCheck(handle)) {
                return;
            }
            remove(handle, publicationKey);
        }
        if (worker.store.released(id)) {
            worker.leases.release(id);
            LiveSecrets.forget(id);
        }
    }

    /** Then the removal stays owed, or the guest row stays, and a later pass does it. */
    private boolean isLeftToItsCheck(RunHandle unit) {
        boolean isChecked = worker.users.isCheckedHere(publication, unit);
        if (isChecked) {
            LOG.debugf("run %s: a check of it still runs on this host; a later pass removes it", unit.runId());
        }
        return isChecked;
    }

    /** The host first: once something is removed, nothing here shows any more that an unnamed build was this host's. */
    private void remove(RunHandle unit, String publicationKey) {
        worker.store.nameBeforeRemoval(new UnnamedBuild(unit, publication));
        publication.destroyHeld(unit, new PublicationKey(publicationKey));
    }

    void published(WorkRunStore.Held held) {
        if (!(held.terminal() instanceof RunResult.RunFinished finished) || finished.pushedRef() == null
                || finished.agentUnobserved()) {
            return;
        }
        String id = held.execution().runId();
        RunHandle handle = worker.unitOf(id);
        if (publication.publicationHeld(handle)) {
            if (isLeftToItsCheck(handle)) {
                return;
            }
            remove(handle, held.execution().work().publicationKey());
        } else if (worker.units().local(id).isPresent()) {
            throw new IllegalStateException("Published resources no longer carry their expected hold");
        }
        if (worker.store.released(id)) {
            worker.leases.release(id);
        }
        LiveSecrets.forget(id); // Whoever records it: nothing here uses them any more.
        LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS);
    }
}
