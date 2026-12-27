package dev.codespire.runworker;

import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Releases the kept work of held builds that can no longer be published: stopped, failed, superseded, or abandoned by a
 * worker that died. Each such build kept its work for ever, and on an arm with a quota each one holds a claim against it.
 *
 * <p>A build that is ready and waits for a person, a later step or a retry is never touched: it has no final result. A
 * finished build keeps its work for {@code spire.run.held-retention}: one command ends a build for a stop, a takeover and
 * a closed ticket, so a person who took the item over can still read what the agent left.
 */
@ApplicationScoped
public class HeldRetention {
    private static final Logger LOG = Logger.getLogger(HeldRetention.class);

    @Inject
    WorkRunStore store;

    @Inject
    HeldReleases releases;

    @Inject
    HeldHosts hosts;

    @Inject
    RunRuntime runtime;

    @Inject
    WorkspaceLeases leases;

    /** Zero keeps everything for ever. */
    @ConfigProperty(name = "spire.run.held-retention")
    Duration retention;

    @Scheduled(every = "${spire.run.held-retention-sweep}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void sweep() {
        hosts.nameOldRows(); // An older worker may have claimed a build after this one started.
        if (retention.isZero() || retention.isNegative() || !(runtime instanceof PublicationRuntime publication)) {
            return;
        }
        List<WorkRunStore.Held> due;
        try {
            due = releases.due(retention);
        } catch (RuntimeException unreadable) {
            LOG.warnf("the builds whose kept work is due for release could not be read (%s); the next sweep tries again",
                    unreadable.getClass().getSimpleName());
            return;
        }
        int removed = 0;
        for (WorkRunStore.Held held : due) {
            removed += release(held, publication) ? 1 : 0;
        }
        if (removed > 0) {
            LOG.infof("the kept work of %d build(s) was released: each ended more than %s ago and can no longer be published",
                    removed, retention);
        }
    }

    /**
     * Marked released only after the removal returned, or when the unit is gone and this worker may say so. A
     * removal that fails marks nothing, and the row comes back in a later sweep. A row that a build has started from
     * since the list was read is left.
     *
     * @return whether this call removed the build's work
     */
    private boolean release(WorkRunStore.Held held, PublicationRuntime publication) {
        String id = held.execution().runId();
        try {
            RunHandle handle = new RunHandle(id, id);
            if (!releases.stillDue(id)) {
                return false;
            }
            boolean found = publication.publicationHeld(handle);
            if (found) {
                publication.destroyHeld(handle, new PublicationKey(held.execution().work().publicationKey()));
                LOG.debugf("run %s: its kept work was removed", id);
            }
            if (!store.released(id)) {
                return found;
            }
            leases.release(id);
            LiveSecrets.forget(id);
            LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS);
            return found;
        } catch (RuntimeException failure) {
            // Class only: a message can quote the unit's decrypted environment.
            LOG.warnf("run %s: its kept work was not released (%s); a later sweep tries again", id,
                    failure.getClass().getSimpleName());
            return false;
        }
    }
}
