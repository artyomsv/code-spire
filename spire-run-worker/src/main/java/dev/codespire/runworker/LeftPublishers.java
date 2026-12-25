package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.WithoutText;
import org.jboss.logging.Logger;

/**
 * The publishers of permits that were given back and that {@link HeldPublication#cleanUp} left: the worker died after the
 * report, or the arm refused. On an arm that keeps no unit for a stored build such an ended container still holds the forge
 * credential, and the next permit may never come. Another arm deletes the credential when its publisher ends.
 */
final class LeftPublishers {

    private static final Logger LOG = Logger.getLogger(LeftPublishers.class);

    private final WorkRunWorker worker;
    private final PublicationRuntime publication;

    LeftPublishers(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    /**
     * Call it after the reports. The next pass sends the next ones, so this one ends at the first publisher that stays: a
     * daemon that gives no answer would hold up each question. It also has the time limit of the other clean-up.
     */
    void remove() {
        if (publication.unitOutlivesItsWork() || !publication.takesBackPermits()) {
            return;
        }
        long began = System.nanoTime();
        for (DeclinedPermits.Left left : worker.declined.leftOn(publication.type().name())) {
            boolean isOver = System.nanoTime() - began >= worker.stored.passLimit().toNanos();
            if (isOver || worker.registry.isStopping() || !isRemoved(left)) {
                return;
            }
        }
    }

    private boolean isRemoved(DeclinedPermits.Left left) {
        try {
            // Such an arm finds a publisher by its run and its permit, so nothing has to be listed for each one.
            RunHandle handle = new RunHandle(left.runId(), left.runId());
            // Under the build's lock, and only while the row still says that this permit pushed nothing. A publisher that is
            // gone already is no failure, and then the row leaves the next pass.
            worker.declined.clearGivenBack(left.runId(),
                    (binding, permit) -> publication.takeBackPermit(handle, binding, permit));
            return true;
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: the publisher of a permit that was given back was not removed; a"
                    + " later pass tries again", left.runId());
            return false;
        }
    }
}
