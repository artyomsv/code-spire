package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.WithoutText;
import org.jboss.logging.Logger;

/**
 * Removes what this host made for a stored build beside the build itself (artyomsv/code-spire#680). A check and a publisher
 * remove their own, and this is for what stayed: the worker died, or the arm refused. Such a container can hold the forge
 * credential, the watchdog keeps it because of its hold, and no other host can see it.
 */
final class GuestUnits {

    private static final Logger LOG = Logger.getLogger(GuestUnits.class);

    private final WorkRunWorker worker;

    private final PublicationRuntime publication;

    GuestUnits(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    /** Ends at the first refusal, as {@link LeftPublishers} does: a daemon that gives no answer would hold up each question. */
    void remove() {
        if (publication.unitOutlivesItsWork()) {
            return; // There the unit is found by its anchor, and only its own host reads the build.
        }
        long began = System.nanoTime();
        for (GuestRows.Guest guest : worker.guests.removable()) {
            boolean isOver = System.nanoTime() - began >= worker.stored.passLimit().toNanos();
            if (isOver || worker.registry.isStopping() || !isRemovedOrInUse(guest)) {
                return;
            }
        }
    }

    private boolean isRemovedOrInUse(GuestRows.Guest guest) {
        if (worker.registry.isExecuting(guest.runId())) {
            return true; // A thread here is not done with it, whatever its rows say.
        }
        try {
            worker.guests.remove(guest,
                    found -> publication.destroyHeld(new RunHandle(found.runId(), found.runId()), found.binding()));
            return true;
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: what this host made for a stored build was not removed; a later pass"
                    + " tries again", guest.runId());
            return false;
        }
    }
}
