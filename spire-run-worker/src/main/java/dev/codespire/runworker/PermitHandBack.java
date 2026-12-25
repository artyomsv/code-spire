package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * A permit that came to a worker that is drained or stops (artyomsv/code-spire#679). Its stop would cut the publication, and
 * another worker may take over what was cut only long after the permit has ended.
 *
 * <p>Not left for the next worker: that one reads no control command from before its start, and the orchestrator sends a
 * permit once. A declined one it takes back, and it sends another.
 */
final class PermitHandBack {

    /**
     * Every worker gets the permit at the same time, and a declined one is refused to all of them. So a living sibling has
     * this long to claim it first. Also in a stop: on Kubernetes it follows "drained" at once.
     */
    static final Duration SIBLING_FIRST = Duration.ofSeconds(4);

    private static final Duration POLL = Duration.ofMillis(100);

    /** The worker's category, as in {@link HeldPublication}. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    /** How the wait is made, so that a test needs none. */
    @FunctionalInterface
    interface Pause {
        void last(Duration wait) throws InterruptedException;
    }

    private final WorkRunWorker worker;

    private final AtomicInteger open = new AtomicInteger();

    Pause pause = wait -> TimeUnit.NANOSECONDS.sleep(wait.toNanos());

    PermitHandBack(WorkRunWorker worker) {
        this.worker = worker;
    }

    /**
     * Declines the permit unless another worker claims it first. The control channel is not ordered, so no cancel waits
     * behind this.
     */
    void handBack(RunCommand.PublishWorkRun request) {
        open.incrementAndGet();
        try {
            if (!uninterrupted(() -> isDeclined(request))) {
                return;
            }
        } finally {
            open.decrementAndGet();
        }
        LOG.infof("run %s: this worker is drained or stops; the orchestrator is asked for another permit", request.runId());
        if (!Thread.currentThread().isInterrupted()) {
            worker.answers.sendOf(request.runId()); // Else any other worker sends it: the row has it.
        }
    }

    private boolean isDeclined(RunCommand.PublishWorkRun request) {
        if (worker.declined.isDeclined(request)) {
            return true; // By the give-back below, or by an earlier copy.
        }
        if (worker.units().publishable(request.runId()).isEmpty()) {
            return false;
        }
        boolean isInterrupted = isWaitInterrupted();
        try {
            return worker.declined.decline(request, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
        } finally {
            if (isInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** An interrupt ends the wait, and its flag is cleared: the connection pool refuses an interrupted thread. */
    private boolean isWaitInterrupted() {
        try {
            pause.last(SIBLING_FIRST);
            return false;
        } catch (InterruptedException stopped) {
            return true;
        }
    }

    /**
     * For the thread that claimed this permit a moment ago and has started no publisher. Never for a recovery: the publisher
     * of an older claim may have pushed.
     *
     * @return whether the worker stops and the build waits again
     */
    boolean gaveBack(RunCommand.PublishWorkRun request) {
        if (!worker.registry.isStopping()) {
            return false;
        }
        open.incrementAndGet();
        try {
            return uninterrupted(() -> {
                boolean isBack = worker.declined.giveBackUnstarted(request);
                if (isBack) {
                    worker.leases.preserve(request.runId());
                }
                return isBack;
            });
        } finally {
            open.decrementAndGet();
        }
    }

    private static boolean uninterrupted(BooleanSupplier step) {
        boolean isInterrupted = Thread.interrupted();
        try {
            return step.getAsBoolean();
        } finally {
            if (isInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** With nothing else in hand a stop is over in a moment, and the database would be closed before the permit is declined. */
    void awaitAll(StopDeadline deadline) {
        while (open.get() > 0 && deadline.timeLeft().isPositive()) {
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(POLL.toNanos(), deadline.timeLeft().toNanos()));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
