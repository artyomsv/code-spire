package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.secrets.WithoutText;
import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * The time that one worker has for one permit. The orchestrator sends a permit once and no recovery knows of one that was not
 * claimed. So a runtime or a database that gives no answer for a moment must not end it: the item would stop, and its finished
 * build with it.
 */
final class PermitTries {

    /** The record of the permit waits meanwhile, and its channel has this much to spare ({@link RunAckBudget}). */
    private static final Duration LIMIT = RunAckBudget.ACK_ALLOWANCE;

    static final Duration BETWEEN = Duration.ofSeconds(1);

    /** Enough for the longest permit. It only keeps the number small. */
    private static final int MOST_DOUBLED = 10;

    /** The worker's category, as in {@link HeldPublication}. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;

    private final RunCommand.PublishWorkRun request;

    private final String runId;

    private final Instant endsAt;

    /** From here on less than half of the life that the permit had on arrival is left. */
    private final Instant lateFrom;

    private boolean hasFailed;

    private boolean isOver;

    private boolean isAnswerKept;

    private boolean isSiblingWaitedFor;

    PermitTries(WorkRunWorker worker, RunCommand.PublishWorkRun request) {
        this.worker = worker;
        this.request = request;
        runId = request.runId();
        Instant expires = request.permit().expiresAt();
        Instant arrived = Instant.now();
        Instant limit = arrived.plus(LIMIT);
        endsAt = expires.isBefore(limit) ? expires : limit;
        lateFrom = arrived.plus(Duration.between(arrived, expires).dividedBy(2));
    }

    RunCommand.PublishWorkRun request() {
        return request;
    }

    /**
     * Until when the permit may be claimed. After a fault that took half of its life it goes back instead: a publisher needs
     * time to start, and one that is too slow for the rest would end the item. The first try has the whole life.
     */
    Instant claimableUntil() {
        return hasFailed ? lateFrom : request.permit().expiresAt();
    }

    /** Asked before a try, which may be slow: the claim itself looks at {@link #claimableUntil} once more. */
    boolean mayClaim() {
        return !isTooLate();
    }

    private boolean isTooLate() {
        return hasFailed && !Instant.now().isBefore(lateFrom);
    }

    /** For a permit that this worker did not claim. Not when its tries are over: a hand-back would only be one more. */
    boolean mustGoBack() {
        return !isOver && (isTooLate() || worker.registry.isStopping());
    }

    /** For a failure before the claim that is not tried again, because a stop began. */
    void failed() {
        hasFailed = true;
    }

    void sendAnswer() {
        isAnswerKept = true; // By the call below, also when it fails.
        worker.answers.sendOf(runId);
    }

    /** On a way out that sent no answer. To ask again after {@link #sendAnswer} could keep one that the broker has. */
    void keepAnswer() {
        if (!isAnswerKept) {
            worker.answers.keep(runId);
        }
    }

    /** What the report of a permit that goes back says. After a fault no sibling was too slow, so it makes no later wait longer. */
    String causeOfReturn() {
        return hasFailed ? RunWorkStoreUnavailable.FAULT_BEFORE_THE_CLAIM : RunWorkStoreUnavailable.PUBLISHER_NOT_READY;
    }

    /**
     * Makes the step again after a failure, until the time is over.
     *
     * @param step looks at the stop itself, because one can begin while this waits. It must leave nothing in hand when it fails
     * @param mayRepeat false once a publisher may push. Then the failure is thrown
     * @return the answer of the step, or false when the time is over
     */
    boolean untilAnswered(BooleanSupplier step, BooleanSupplier mayRepeat) {
        while (true) {
            isAnswerKept = false; // The step may bring a new one.
            try {
                return step.getAsBoolean();
            } catch (RuntimeException failure) {
                if (!mayRepeat.getAsBoolean()) {
                    throw failure;
                }
                if (!isOneMoreDue(failure)) {
                    isOver = true;
                    LOG.errorf(WithoutText.of(failure), "run %s: its permit could not be handled in its time, and this worker"
                            + " does not try it again", runId);
                    return false;
                }
            }
        }
    }

    /** Waits before it says yes. Only the first failure is logged: a fault can last for hundreds of tries. */
    private boolean isOneMoreDue(RuntimeException failure) {
        boolean isFirst = !hasFailed;
        hasFailed = true;
        if (!isTimeLeft()) {
            return false;
        }
        if (isFirst) {
            LOG.warnf(WithoutText.of(failure), "run %s: its permit could not be handled; it is tried again each second", runId);
        }
        try {
            worker.handBacks.pause.last(BETWEEN);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return true; // One more, at once: in a stop it can still give the permit back.
        }
        return isTimeLeft();
    }

    private boolean isTimeLeft() {
        return !Thread.currentThread().isInterrupted() && Instant.now().isBefore(endsAt) && isStopTimeLeft();
    }

    /** True without a stop. Its clock is asked only in a stop: to ask it starts it. */
    boolean isStopTimeLeft() {
        return !worker.registry.isStopping() || worker.deadline.timeLeft().isPositive();
    }

    /**
     * Gives a living sibling time to claim the permit first, once for all tries.
     *
     * @param notReadyBefore how many permits of this delivery went back already because no publisher was ready. A sibling that
     *                       was too slow then gets twice the time with each
     * @return whether the wait was interrupted. The flag of the thread is cleared then: the connection pool refuses an
     *         interrupted thread
     */
    boolean isInterruptedForTheSibling(int notReadyBefore) {
        if (isSiblingWaitedFor) {
            return false;
        }
        isSiblingWaitedFor = true;
        Duration left = siblingTime(notReadyBefore);
        try {
            while (left.isPositive()) {
                worker.handBacks.pause.last(shorter(left, PermitHandBack.SIBLING_FIRST));
                left = worker.registry.isStopping() ? Duration.ZERO : left.minus(PermitHandBack.SIBLING_FIRST);
            }
            return false;
        } catch (InterruptedException stopped) {
            return true;
        }
    }

    /**
     * At most half of what is left, of the permit and of a stop, so that the give-back still has its time. A stop has no time
     * for more than the first wait.
     */
    private Duration siblingTime(int notReadyBefore) {
        Duration half = Duration.between(Instant.now(), endsAt).dividedBy(2);
        if (worker.registry.isStopping()) {
            Duration halfOfTheStop = worker.deadline.timeLeft().dividedBy(2);
            return shorter(PermitHandBack.SIBLING_FIRST, shorter(half, halfOfTheStop));
        }
        int doubled = Math.min(notReadyBefore, MOST_DOUBLED);
        return shorter(PermitHandBack.SIBLING_FIRST.multipliedBy(1L << doubled), half);
    }

    private static Duration shorter(Duration one, Duration other) {
        return one.compareTo(other) < 0 ? one : other;
    }
}
