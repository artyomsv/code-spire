package dev.codespire.runworker;

import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.secrets.WithoutText;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Deletes the objects of builds that were released: published, replaced, empty, or ended long ago. The release itself does
 * not wait for this, so a store that is down holds up no disk. Any worker does it, whichever arm built it.
 */
@ApplicationScoped
public class HeldObjectSweep {

    private static final Logger LOG = Logger.getLogger(HeldObjectSweep.class);

    @Inject
    HeldObjects objects;

    @Inject
    BuildStoreCalls calls;

    @Scheduled(every = "${spire.run.object-sweep}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void sweep() {
        List<HeldObjects.Owed> owed;
        try {
            owed = objects.owedDeletes();
        } catch (RuntimeException unreadable) {
            LOG.warn("the objects of released builds could not be read; the next sweep tries again", WithoutText.of(unreadable));
            return;
        }
        Set<UUID> silent = new HashSet<>();
        for (HeldObjects.Owed object : owed) {
            if (!silent.contains(object.storeId()) && !isAnswered(object)) {
                silent.add(object.storeId());
            }
        }
    }

    /** @return false when the store gave no answer, so the next object of it would only wait for the same time limit */
    private boolean isAnswered(HeldObjects.Owed object) {
        try {
            calls.delete(object.storeId(), object.name());
            objects.deleted(object.runId());
            return true;
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: its object was not deleted from build store %s (%s); a later sweep tries again",
                    object.runId(), object.storeId(), BuildStoreCalls.nameOf(failure));
            return !(failure instanceof ObjectStoreException named && named.fault() == StoreFault.UNREACHABLE);
        }
    }
}
