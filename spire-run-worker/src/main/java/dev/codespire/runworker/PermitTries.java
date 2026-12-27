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

    static final Duration BETWEEN = Duration.ofSeconds(1);

    /** Enough for the longest permit. It only keeps the number small. */
    private static final int MOST_DOUBLED = 10;

    /** The worker's category, as in {@link HeldPublication}. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;

    private final RunCommand.PublishWorkRun request;

    private final String runId;

    private final Instant endsAt;

    /** Half of the time to {@link #endsAt}. */
    private final Instant lateFrom;

    /** What has the turn of this permit ({@link PermitTurns}), and what a stop waits for. */
    private Object holder = this;

    /** By a fault, or by the wait for its turn. */
    private boolean hasLostTime;

    private boolean isFaultLogged;

    private boolean isGoingBack;

    private boolean isClaimOwn;

    private boolean isAnswerKept;

    private boolean isSiblingWaitedFor;

    PermitTries(WorkRunWorker worker, RunCommand.PublishWorkRun request) {
        this.worker = worker;
        this.request = request;
        runId = request.runId();
        Instant expires = request.permit().expiresAt();
        Instant arrived = Instant.now();
        Instant limit = arrived.plus(worker.handBacks.limit);
        endsAt = expires.isBefore(limit) ? expires : limit;
        lateFrom = arrived.plus(Duration.between(arrived, endsAt).dividedBy(2));
    }

    RunCommand.PublishWorkRun request() {
        return request;
    }

    Object holder() {
        return holder;
    }

    void heldBy(HeldPublication publication) {
        holder = publication;
    }

    /**
     * Until when the permit may be claimed. After a fault, or a wait for its turn, that took half of its life it goes back
     * instead: a publisher needs time to start, and one that is too slow for the rest would end the item. Else the first try
     * has the whole life.
     */
    Instant claimableUntil() {
        return hasLostTime ? lateFrom : request.permit().expiresAt();
    }

    /**
     * Whether it is not {@link #claimableUntil too late}. Asked before a try, by the claim itself, and after it: the answer of
     * a claim can take long too.
     */
    boolean mayClaim() {
        return !isTooLate();
    }

    private boolean isTooLate() {
        return hasLostTime && !Instant.now().isBefore(lateFrom);
    }

    /** @param isOwn whether the last claim is in the row, or may be. Then the build was ready before it, so nobody published it */
    void ownsTheClaim(boolean isOwn) {
        isClaimOwn = isOwn;
    }

    boolean isClaimOwn() {
        return isClaimOwn;
    }

    /** For a permit that this worker did not claim. {@link PermitHandBack#handBack} looks at the time of a stop itself. */
    boolean mustGoBack() {
        return Instant.now().isBefore(request.permit().expiresAt()) && (isTooLate() || worker.registry.isStopping());
    }

    /** From here on a wait for the turn may take all the time that is left. */
    void goesBack() {
        isGoingBack = true;
    }

    /**
     * Waits until this permit may ask the arm and the database. A stop needs no turn: it has no time for the wait.
     *
     * @return false when that took too long. Before it goes back, the wait ends while there is time to give it back
     */
    boolean hasTurn() {
        PermitTurns turns = worker.handBacks.turns;
        if (turns.isTakenAtOnce(holder)) {
            return true;
        }
        hasLostTime |= !isGoingBack;
        Instant last = isGoingBack ? endsAt : lateFrom;
        try {
            if (turns.take(holder, () -> !worker.registry.isStopping() && Instant.now().isBefore(last))
                    || worker.registry.isStopping()) {
                return true;
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return true; // The process ends.
        }
        LOG.warnf("run %s: its permit waited too long for the permits before it; %s", runId,
                isGoingBack ? "it could not go back" : "it goes back unused");
        return false;
    }

    /** @return whether the wait came to its end and this permit has its turn again */
    boolean withoutTurn(BooleanSupplier wait) {
        worker.handBacks.turns.end(holder); // Others may use it meanwhile.
        return wait.getAsBoolean() && hasTurn();
    }

    /** For a failure that is not counted by {@link #untilAnswered}, or not yet. */
    void failed() {
        hasLostTime = true;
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

    /** What the report of a permit that goes back says. After lost time no sibling was too slow, so it makes no later wait longer. */
    String causeOfReturn() {
        return hasLostTime ? RunWorkStoreUnavailable.FAULT_BEFORE_THE_CLAIM : RunWorkStoreUnavailable.PUBLISHER_NOT_READY;
    }

    /**
     * Makes the step in this permit's turn, and again after a failure, until the time is over. Between two tries it has no turn.
     *
     * @param step looks at the stop itself, because one can begin while this waits. It must leave nothing in hand when it fails
     * @param mayRepeat false once a publisher may push. Then the failure is thrown
     * @return the answer of the step, or false when the time is over
     */
    boolean untilAnswered(BooleanSupplier step, BooleanSupplier mayRepeat) {
        while (hasTurn()) {
            isAnswerKept = false; // The step may bring a new one.
            try {
                return inTurn(step);
            } catch (RuntimeException failure) {
                if (!mayRepeat.getAsBoolean()) {
                    throw failure;
                }
                if (!isOneMoreDue(failure)) {
                    LOG.errorf(WithoutText.of(failure), "run %s: its permit could not be handled in its time, and this worker"
                            + " does not try it again", runId);
                    return false;
                }
            }
        }
        return false;
    }

    private boolean inTurn(BooleanSupplier step) {
        try {
            return step.getAsBoolean();
        } finally {
            worker.handBacks.turns.end(holder);
        }
    }

    /** Waits before it says yes. Only the first failure is logged: a fault can last for hundreds of tries. */
    private boolean isOneMoreDue(RuntimeException failure) {
        hasLostTime = true;
        if (!isTimeLeft()) {
            return false;
        }
        if (!isFaultLogged) {
            isFaultLogged = true;
            LOG.warnf(WithoutText.of(failure), "run %s: its permit could not be handled; it is tried again each second", runId);
        }
        return isInterruptedInThePause() || isTimeLeft(); // After an interrupt one more, at once: it can still go back.
    }

    boolean isInterruptedInThePause() {
        try {
            worker.handBacks.pause.last(BETWEEN);
            return false;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    boolean isTimeLeft() {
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
                worker.handBacks.turns.end(holder);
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
