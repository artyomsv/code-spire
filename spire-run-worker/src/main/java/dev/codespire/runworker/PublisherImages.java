package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.secrets.WithoutText;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import org.jboss.logging.Logger;

/**
 * Gets the image of a publisher before a permit is used. Nothing on a host holds the image of a build that only a build store
 * has, so it can be pruned while the build waits, and its pull can take longer than the permit lives. Such a permit is not
 * taken: the orchestrator sends another one, and this worker pulls meanwhile.
 */
final class PublisherImages {

    private static final Logger LOG = Logger.getLogger(PublisherImages.class);

    private enum Pull { RUNNING, FAILED }

    private final WorkRunWorker worker;

    /** Only of images that are not here. */
    private final Map<String, Pull> pulls = new ConcurrentHashMap<>();

    /** Not the caller's thread: the next cancel and the next permit wait behind it. Not final: a test pulls when it wants. */
    Executor threads = pull -> Thread.ofVirtual().name("publisher-image").start(pull);

    PublisherImages(WorkRunWorker worker) {
        this.worker = worker;
    }

    /**
     * Whether this permit is not taken, because the image of its publisher is not here. Only a build that waits gives its
     * permit back: one that is being published may have a publisher already. After a pull that failed the next permit is
     * taken, so that a delivery whose image is nowhere ends and does not wait for ever.
     */
    boolean isAwaited(RunCommand.PublishWorkRun request, PublicationRuntime publication) {
        Optional<String> image = worker.store.find(request.runId()).map(WorkRunStore.Held::unit)
                .map(unit -> unit.publisher().image());
        if (image.isEmpty()) {
            return false;
        }
        boolean isHere = isHere(request.runId(), publication, image.orElseThrow());
        // Forgotten also when the image is here: a pull that failed long ago says nothing about the next time that it is gone.
        boolean isPullFailed = pulls.remove(image.orElseThrow(), Pull.FAILED);
        if (isHere || isPullFailed || !worker.declined.decline(request)) {
            return false;
        }
        LOG.warnf("run %s: the image of its publisher is not here; it is pulled now, and the publication waits",
                request.runId());
        if (pulls.putIfAbsent(image.orElseThrow(), Pull.RUNNING) == null) {
            threads.execute(() -> pull(publication, image.orElseThrow()));
        }
        return true;
    }

    /** No answer counts as yes: a claimed permit is tried again by the recovery, and one that is dropped here by nobody. */
    private static boolean isHere(String runId, PublicationRuntime publication, String image) {
        try {
            return publication.hasPublisherImage(image);
        } catch (RuntimeException unanswered) {
            LOG.warnf(WithoutText.of(unanswered), "run %s: nobody could say whether the image of its publisher is here (%s);"
                    + " its publication goes on", runId, unanswered.getClass().getSimpleName());
            return true;
        }
    }

    private void pull(PublicationRuntime publication, String image) {
        try {
            publication.fetchPublisherImage(image);
            pulls.remove(image);
        } catch (RuntimeException failure) {
            pulls.put(image, Pull.FAILED);
            LOG.warnf(WithoutText.of(failure), "The image of a publisher could not be pulled (%s)",
                    failure.getClass().getSimpleName());
        }
    }
}
