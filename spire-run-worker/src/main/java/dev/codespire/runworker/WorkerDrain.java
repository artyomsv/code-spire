package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.health.SmallRyeHealthReporter;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * Lets this worker finish what it has before it is stopped (artyomsv/code-spire#678). {@code spire-drain}, a script in the
 * image, asks for it and waits for the answer ({@link DrainRequests}).
 *
 * <p>A drain is not a stop. {@link RunRegistry#stop} is not called, so each run ends in its own time and reports its own
 * result, and the heartbeat, the control commands and the recovery go on. It cannot be taken back: a worker that drained
 * takes nothing until it is started again. A permit that comes in the drain is still used; one that comes after the answer is
 * given back ({@link WorkRunWorker#handBack}), because the stop would cut its publication.
 *
 * <p>Each request gets an answer of its own. What one was told is never kept for the next.
 */
@ApplicationScoped
public class WorkerDrain {

    /** The one answer that the script takes for success. Every other text is a reason. */
    static final String DRAINED = "drained";

    /** The messaging channels start at {@code LIBRARY_BEFORE}, and {@link #look} may run soon after. */
    static final int BEFORE_THE_CHANNELS = Interceptor.Priority.LIBRARY_BEFORE - 10;

    private static final Logger LOG = Logger.getLogger(WorkerDrain.class);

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

    DrainRequests requests = new DrainRequests(DrainRequests.DIRECTORY);

    /** What a liveness probe would be told; a test replaces it. */
    BooleanSupplier isNotLive = () -> health.getLiveness().isDown();

    /** They hear when nothing is in hand. One leaves this list when its answer is written, or when it waits no longer. */
    private final List<Path> waiting = new ArrayList<>();

    /** Refused, with the reason, until that is written. */
    private final Map<Path, String> refused = new LinkedHashMap<>();

    /** What the log said last. */
    private boolean isCalledDrained;

    synchronized void open(@Observes @Priority(BEFORE_THE_CHANNELS) StartupEvent event) {
        requests.open();
    }

    @Scheduled(every = "1s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public synchronized void look() {
        requests.take().forEach(this::accept);
        refused.entrySet().removeIf(request ->
                requests.answer(request.getKey(), request.getValue()) != DrainRequests.Answer.NOT_WRITTEN);
        if (!hand.isDraining()) {
            return;
        }
        logWhetherItIsDrained();
        if (!waiting.isEmpty() && !hand.whenEmpty(() -> answerAll(DRAINED))) {
            endWithoutAHeartbeat();
        }
    }

    /**
     * On Kubernetes the script runs for a restart by the liveness probe too, and shares a short time with the stop. The
     * stop needs it more: it reports the runs that end with this worker. A worker that drains and has nothing left can
     * say so at once, whatever its liveness is.
     */
    private void accept(Path request) {
        boolean isDone = hand.isDraining() && hand.isEmpty();
        if (!isDone && isRestarted()) {
            String why = hand.isDraining() ? "this worker drains, but its liveness is down"
                    : "nothing was drained, because this worker's liveness is down";
            LOG.warnf("%s: it takes the stop as it is", why);
            refused.put(request, why + stillInHand());
            return;
        }
        waiting.add(request);
        if (!hand.isDraining()) {
            begin();
        }
    }

    private void begin() {
        // In this order. A command that is read before the channel closes is refused, and the orchestrator sends no more.
        hand.drain();
        status.report();
        channels.leaveAll();
        LOG.infof("this worker drains: it takes no new work and finishes %s", inHand());
    }

    private boolean isRestarted() {
        try {
            return isNotLive.getAsBoolean();
        } catch (RuntimeException unknown) {
            LOG.warn("this worker's liveness could not be read; it drains", unknown);
            return false;
        }
    }

    /** For whoever reads the log and waits with no script. An answer that is not sent can be owed after the end. */
    private void logWhetherItIsDrained() {
        boolean isDrained = hand.isEmpty();
        if (isDrained == isCalledDrained) {
            return;
        }
        isCalledDrained = isDrained;
        if (isDrained) {
            LOG.info("this worker is drained: nothing is in hand");
        } else {
            LOG.infof("this worker drained and has work again: %s", inHand());
        }
    }

    private void endWithoutAHeartbeat() {
        Duration age = heartbeat.age();
        if (!heartbeat.overLimit(age)) {
            return;
        }
        LOG.errorf("the drain ends early: the lease heartbeat has not been written for %ds, so another worker will"
                + " take this one's runs. In hand: %s", age.toSeconds(), inHand());
        answerAll("the lease heartbeat has not been written for " + age.toSeconds() + " s" + stillInHand());
    }

    /** @return whether somebody has the answer. A caller that ended by itself stops nobody, so it does not count */
    private boolean answerAll(String text) {
        boolean isTold = false;
        for (Path request : List.copyOf(waiting)) {
            DrainRequests.Answer answer = requests.answer(request, text);
            isTold |= answer == DrainRequests.Answer.WRITTEN;
            if (answer != DrainRequests.Answer.NOT_WRITTEN) {
                waiting.remove(request);
            }
        }
        return isTold;
    }

    private String stillInHand() {
        return "; still in hand: " + inHand();
    }

    private String inHand() {
        List<String> names = hand.names();
        return names.isEmpty() ? "nothing" : String.join(", ", names);
    }
}
