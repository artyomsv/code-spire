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

    /** Call it after the reports: a removal can take minutes. */
    void remove() {
        if (publication.unitOutlivesItsWork() || !publication.takesBackPermits()) {
            return;
        }
        for (DeclinedPermits.Left left : worker.declined.leftOn(publication.type().name())) {
            if (worker.registry.isStopping()) {
                return;
            }
            removeOne(left);
        }
    }

    private void removeOne(DeclinedPermits.Left left) {
        try {
            RunHandle handle = worker.unitOf(left.runId());
            if (!publication.publisherGone(handle, left.permit())) {
                // Under the build's lock, and only while the row still says that this permit pushed nothing.
                worker.declined.clearGivenBack(left.runId(),
                        (binding, permit) -> publication.takeBackPermit(handle, binding, permit));
            }
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: the publisher of a permit that was given back was not removed; a"
                    + " later pass tries again", left.runId());
        }
    }
}
