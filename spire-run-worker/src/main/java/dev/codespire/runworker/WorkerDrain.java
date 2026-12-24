package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.health.SmallRyeHealthReporter;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * Lets this worker finish what it has before it is stopped (artyomsv/code-spire#678). {@code spire-drain}, a script in the
 * image, asks for it with a file and waits for the answer in another one: a container has no other way in that needs no
 * port and no credential.
 *
 * <p>A drain is not a stop. {@link RunRegistry#stop} is not called, so each run ends in its own time and reports its own
 * result, and the heartbeat, the control commands and the recovery go on. It cannot be taken back: a worker that drained
 * takes nothing until it is started again.
 */
@ApplicationScoped
public class WorkerDrain {

    /** The script asks. */
    static final String ASKED = "spire-drain";

    /** The worker has seen it. Without this answer the script gives up early. */
    static final String SEEN = "spire-draining";

    /** The drain is over. Empty only when nothing was left, else one line that says why it ended or did not begin. */
    static final String ENDED = "spire-drained";

    /** The messaging channels start at {@code LIBRARY_BEFORE}, and {@link #look} may run soon after. */
    static final int BEFORE_THE_CHANNELS = Interceptor.Priority.LIBRARY_BEFORE - 10;

    private static final Logger LOG = Logger.getLogger(WorkerDrain.class);

    /** Fixed, because the script has no way to read this worker's configuration. */
    Path directory = Path.of("/tmp");

    @Inject
    WorkInHand hand;

    @Inject
    RunChannels channels;

    @Inject
    RunWorkerStatusReporter status;

    @Inject
    HeartbeatLiveness heartbeat;

    @Inject
    SmallRyeHealthReporter health;

    /** What a liveness probe would be told; a test replaces it. */
    BooleanSupplier isNotLive = () -> health.getLiveness().isDown();

    private boolean isSeen;

    private boolean isOver;

    /** Over because nothing was in hand. A permit or a recovery can still bring something after that. */
    private boolean isDrained;

    /** A container that is started again keeps its files, and the old question is not for the new process. */
    synchronized void clean(@Observes @Priority(BEFORE_THE_CHANNELS) StartupEvent event) {
        for (String file : List.of(ASKED, SEEN, ENDED)) {
            try {
                Files.deleteIfExists(directory.resolve(file));
            } catch (IOException kept) {
                isOver = true;
                LOG.warnf(kept, "%s could not be deleted: this worker cannot be drained", directory.resolve(file));
            }
        }
    }

    @Scheduled(every = "1s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public synchronized void look() {
        takeTheAnswerBack();
        if (isOver || !isSeen && !Files.exists(directory.resolve(ASKED))) {
            return;
        }
        if (!isSeen) {
            isSeen = true;
            begin();
        }
        if (!isOver) {
            endWhenDone();
        }
    }

    /** Whoever asks again must hear of a publication that began after the drain had ended. */
    private void takeTheAnswerBack() {
        if (!isDrained || hand.isEmpty()) {
            return;
        }
        try {
            Files.deleteIfExists(directory.resolve(ENDED));
            isDrained = false;
            isOver = false;
            LOG.infof("this worker drained and has work again: %s", inHand());
        } catch (IOException kept) {
            LOG.warnf(kept, "%s could not be deleted: it still says that nothing is in hand", directory.resolve(ENDED));
        }
    }

    private void begin() {
        write(SEEN, "");
        if (isRestarted()) {
            LOG.warn("this worker was asked to drain while its liveness is down: it takes the stop as it is");
            end("nothing was drained, because this worker's liveness is down" + stillInHand());
            return;
        }
        // In this order. A command that is read before the channel closes is refused, and the orchestrator sends no more.
        hand.drain();
        status.report();
        channels.leaveAll();
        LOG.infof("this worker drains: it takes no new work and finishes %s", inHand());
    }

    /**
     * On Kubernetes the script runs for a restart by the liveness probe too, and shares a short time with the stop. The
     * stop needs it more: it reports the runs that end with this worker.
     */
    private boolean isRestarted() {
        try {
            return isNotLive.getAsBoolean();
        } catch (RuntimeException unknown) {
            LOG.warn("this worker's liveness could not be read; it drains", unknown);
            return false;
        }
    }

    private void endWhenDone() {
        if (hand.isEmpty()) {
            LOG.info("this worker is drained: nothing is in hand");
            isDrained = true;
            end("");
            return;
        }
        Duration age = heartbeat.age();
        if (heartbeat.overLimit(age)) {
            LOG.errorf("the drain ends early: the lease heartbeat has not been written for %ds, so another worker will"
                    + " take this one's runs. In hand: %s", age.toSeconds(), inHand());
            end("the lease heartbeat has not been written for " + age.toSeconds() + " s" + stillInHand());
        }
    }

    /** An empty text says that the worker is drained, so a drain that did not get there must give a reason. */
    private void end(String text) {
        isOver = true;
        write(ENDED, text);
    }

    private String stillInHand() {
        return "; still in hand: " + inHand() + "\n";
    }

    private String inHand() {
        List<String> names = hand.names();
        return names.isEmpty() ? "nothing" : String.join(", ", names);
    }

    /** Moved into place whole: the script takes a file that it sees for the complete answer. */
    private void write(String file, String text) {
        Path whole = directory.resolve(file);
        Path begun = directory.resolve(file + ".part");
        try {
            Files.writeString(begun, text);
            Files.move(begun, whole, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException refused) {
            LOG.warnf(refused, "%s could not be written: whoever waits for this drain waits until its time is over", whole);
        }
    }
}
