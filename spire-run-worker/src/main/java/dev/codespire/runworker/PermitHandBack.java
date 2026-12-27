package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.secrets.WithoutText;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * A permit that goes back unused (artyomsv/code-spire#679): a fault or the wait for its turn left it too short, or it came to
 * a worker that is drained or stops. That stop would cut the publication, and another worker may take over what was cut only
 * long after the permit has ended.
 *
 * <p>Not left for the next worker: that one reads no control command from before its start, and the orchestrator sends a
 * permit once. A declined one it takes back, and it sends another.
 */
final class PermitHandBack {

    /**
     * Every worker gets the permit at the same time, and a declined one is refused to all of them. So a living sibling has
     * this long to claim it first. Also in a stop: on Kubernetes it follows "drained" at once. A drained worker waits longer
     * when the delivery came back before ({@link PermitTries}).
     */
    static final Duration SIBLING_FIRST = Duration.ofSeconds(4);

    /** How often a give-back that failed is made again. */
    private static final int MORE_GIVE_BACKS = 2;

    private static final Duration POLL = Duration.ofMillis(100);

    /** The worker's category, as in {@link HeldPublication}. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    /** How the wait is made, so that a test needs none. */
    @FunctionalInterface
    interface Pause {
        void last(Duration wait) throws InterruptedException;
    }

    private final WorkRunWorker worker;

    /** One for each permit that can still go back, and for each takeover that can still give its lease back. A stop waits for them. */
    private final Set<Object> open = ConcurrentHashMap.newKeySet();

    /** Runs whose lease the database did not take back. A stop tries again. */
    private final Set<String> owed = ConcurrentHashMap.newKeySet();

    final PermitTurns turns = new PermitTurns();

    /** How long a permit is tried. Its record waits meanwhile, and the channel has this much to spare ({@link RunAckBudget}). */
    Duration limit = RunAckBudget.ACK_ALLOWANCE;

    Pause pause = wait -> TimeUnit.NANOSECONDS.sleep(wait.toNanos());

    PermitHandBack(WorkRunWorker worker) {
        this.worker = worker;
    }

    /** @param permit any object that stands for this one delivery of a permit, or for this one takeover */
    void begins(Object permit) {
        open.add(permit);
    }

    /** Also when it ended before. A publication ends here just before its publisher may push. */
    void ends(Object permit) {
        open.remove(permit);
        turns.end(permit);
    }

    /** Whether this worker stops and nothing of this permit may push yet. After that nothing goes back. */
    boolean mayGoBack(Object permit) {
        return worker.registry.isStopping() && open.contains(permit);
    }

    /**
     * A permit that arrived. It is in hand from here on: a drain and a stop wait for it, also before its thread begins.
     */
    TakenPermit taken(RunCommand.PublishWorkRun request) {
        PermitTries tries = new PermitTries(worker, request);
        if (!worker.hand.enterInADrain(request.runId())) { // This worker has said that it is drained, and the stop follows.
            begins(tries);
            return new TakenPermit(() -> handBack(tries), () -> letsGo(tries));
        }
        Runnable publication = publication(tries);
        return new TakenPermit(leaving(request.runId(), publication), leaving(request.runId(), () -> letsGo(tries)));
    }

    private Runnable leaving(String runId, Runnable last) {
        return () -> {
            try {
                last.run();
            } finally {
                worker.hand.leave(runId);
            }
        };
    }

    /** Nothing was done with it. The row may still have an answer of its run that nobody sent. */
    private void letsGo(PermitTries tries) {
        try {
            tries.keepAnswer();
        } finally {
            ends(tries.holder());
        }
    }

    /** As {@link #taken}, for a permit that is in hand already. */
    Runnable publication(PermitTries tries) {
        if (!(worker.runtime instanceof PublicationRuntime arm)) {
            return () -> { };
        }
        HeldPublication held = new HeldPublication(worker, arm);
        tries.heldBy(held);
        begins(held); // Before the look at the stop, so one that comes later waits for this permit.
        return () -> worker.publish(tries, held);
    }

    /**
     * Declines the permit unless another worker claims it first. A failure is tried again as long as the permit lives. Never
     * once the time of a stop is over: the process would be ended by force, or its database closed under this.
     *
     * @param tries what this worker did with the permit already
     */
    void handBack(PermitTries tries) {
        begins(tries);
        tries.goesBack();
        try {
            if (!tries.isStopTimeLeft() || !tries.untilAnswered(() -> isDeclined(tries), () -> true)) {
                return;
            }
            LOG.infof("run %s: its permit goes back unused; the orchestrator is asked for another one", tries.request().runId());
            if (!Thread.currentThread().isInterrupted()) {
                tries.sendAnswer(); // Else any other worker sends it: the row has it.
            }
        } finally {
            ends(tries);
        }
    }

    private boolean isDeclined(PermitTries tries) {
        boolean isLate = Thread.currentThread().isInterrupted(); // Then there is no time to wait for a sibling.
        return uninterrupted(() -> isDeclined(tries, isLate));
    }

    private boolean isDeclined(PermitTries tries, boolean isLate) {
        RunCommand.PublishWorkRun request = tries.request();
        DeclinedRows.Standing standing = worker.declined.standing(request);
        if (standing.isDeclined()) {
            return true; // By the give-back below, or by an earlier copy.
        }
        if (worker.units().publishable(request.runId()).isEmpty() || worker.elsewhere.isKnownElsewhere(request.runId())) {
            return false;
        }
        boolean isInterrupted = !isLate && tries.isInterruptedForTheSibling(standing.notReadyBefore());
        try {
            return tries.hasTurn() && tries.isStopTimeLeft() && worker.declined.decline(request, tries.causeOfReturn());
        } finally {
            if (isInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * After a claim and the read of its row, which may have taken long: a stop may have begun, or too little of the permit is
     * left. In the second case this worker does nothing more for the run, also when another one has taken it over meanwhile.
     *
     * @return whether no publisher may be asked for
     */
    boolean endsAfterTheClaim(PermitTries tries) {
        if (tries.mayClaim()) {
            return gaveBack(tries);
        }
        givesUp(tries);
        return true;
    }

    /**
     * For the thread that claimed this permit itself and started no publisher. Never for a recovery, and never for a claim of
     * an earlier try or copy: a recovery of this worker has the same owner, and its publisher may have pushed. The row refuses
     * it when another worker took the publication over meanwhile.
     *
     * @return whether the worker stops, or it is too late for a publisher, and the build waits again
     */
    boolean gaveBack(PermitTries tries) {
        if (!tries.isClaimOwn() || !worker.registry.isStopping() && tries.mayClaim()) {
            return false;
        }
        return uninterrupted(() -> {
            String id = tries.request().runId();
            boolean isBack = worker.declined.giveBackOwn(tries.request(), worker.leases.ownerId(), tries.causeOfReturn());
            if (isBack) {
                letGo(id);
                LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS); // The next permit brings its own.
            }
            return isBack;
        });
    }

    /**
     * {@link #gaveBack}, or else the lease at least: then a living worker goes on with the claim at once. A failure is
     * only logged.
     */
    void givesUp(PermitTries tries) {
        boolean isBack = false;
        try {
            isBack = isBackInTheEnd(tries);
        } finally {
            if (!isBack) {
                letGo(tries.request().runId());
            }
        }
    }

    private boolean isBackInTheEnd(PermitTries tries) {
        for (int more = MORE_GIVE_BACKS; ; more--) {
            try {
                return gaveBack(tries);
            } catch (RuntimeException failure) {
                if (more == 0 || !tries.isTimeLeft() || tries.isInterruptedInThePause()) {
                    LOG.warnf(WithoutText.of(failure), "run %s: its claim could not be given back; a recovery goes on with it",
                            tries.request().runId());
                    return false;
                }
            }
        }
    }

    /**
     * This worker does nothing more for the run, so another one may take it at once. Also from a thread that the stop
     * interrupted. When the database does not answer, a stop tries again until its time is over ({@link #awaitAll}).
     */
    void letGo(String runId) {
        uninterrupted(() -> {
            worker.registry.forget(runId);
            boolean isBack = worker.leases.preserve(runId);
            return isBack ? owed.remove(runId) : owed.add(runId);
        });
    }

    /** Only in a stop: nothing takes a run in hand any more, and one that is in hand since its lease failed keeps it. */
    private boolean areLeasesBack(StopDeadline deadline) {
        for (String runId : owed) {
            if (!deadline.timeLeft().isPositive()) {
                return false; // A database that hangs takes seconds for each one.
            }
            if (worker.registry.isExecuting(runId) || worker.leases.preserve(runId)) {
                owed.remove(runId);
            }
        }
        return owed.isEmpty();
    }

    /**
     * The leases also while a permit is open: that one can take all the time of the stop. The permits are looked at first,
     * because a lease is owed before its permit or its takeover ends.
     */
    private boolean isAllBack(StopDeadline deadline) {
        boolean isNoneOpen = open.isEmpty();
        return areLeasesBack(deadline) && isNoneOpen;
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

    /**
     * With nothing else in hand a stop is over in a moment, and the database would be closed before the permit is declined and
     * that is reported, or before the lease of a takeover is back.
     */
    void awaitAll(StopDeadline deadline) {
        while (!isAllBack(deadline) && deadline.timeLeft().isPositive()) {
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(POLL.toNanos(), deadline.timeLeft().toNanos()));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
