package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The longest that any work of this worker may last, from its claim to its answer. A drain must wait that long
 * ({@link DrainTime}). Every wait with a limit inside a run belongs in here, a configured one with its setting. A call to
 * Docker, to the API server or to the database that does not answer has no limit that could be counted.
 */
final class LongestWork {

    /** The limit numbers of a run's credential, which must be at the broker before the failure that needs them. */
    private static final int OBSERVATIONS = 1;

    private static final int RESULTS_OF_A_READ_ONLY_RUN = 1;

    /** The full result, and the short one when the broker says that the full one is too large ({@link LaneResults#emit}). */
    private static final int RESULTS_OF_A_PUSHING_RUN = 2;

    private final RunAckBudget budget;

    private final Duration brokerWait;

    LongestWork(RunAckBudget budget) {
        this.budget = budget;
        this.brokerWait = Duration.ofSeconds(budget.resultAckSeconds);
    }

    Duration length() {
        List<Duration> each = new ArrayList<>();
        each.add(SignInSession.longest(budget.signIns, brokerWait));
        each.add(readOnlyRun());
        if (budget.buildLane.isOn()) {
            each.add(pushingRun());
            each.add(heldBuild());
        }
        return Collections.max(each);
    }

    /** A review, a specification or a plan. Only this worker's memory holds its result, so the wait for the broker counts. */
    private Duration readOnlyRun() {
        return budget.reviewBudget().whole().plus(budget.runtime.removalWindow(LaneWork.DRAFT))
                .plus(brokerWait.multipliedBy(OBSERVATIONS + RESULTS_OF_A_READ_ONLY_RUN));
    }

    /** A {@code /fix} or a manual run. */
    private Duration pushingRun() {
        return budget.reviewBudget().whole().plus(latePublisher()).plus(budget.runtime.removalWindow(LaneWork.PUSHING_RUN))
                .plus(brokerWait.multipliedBy(OBSERVATIONS + RESULTS_OF_A_PUSHING_RUN));
    }

    private Duration latePublisher() {
        return budget.runtime.refusalOf(LaneWork.PUSHING_RUN).isPresent() ? Duration.ZERO : budget.runtime.publishWindow();
    }

    /**
     * It may first wait for the checks of the build it starts from. No wait for its result: that is stored before it is sent,
     * so the next worker can send it.
     */
    private Duration heldBuild() {
        Duration build = budget.buildBudget().whole().plus(brokerWait.multipliedBy(OBSERVATIONS));
        return budget.isHolding() ? build.plus(HeldBuildUsers.LONGEST_WAIT).plus(StoredBuilds.QUESTIONS_OF_A_BUILD)
                .plus(budget.runtime.removalWindow(LaneWork.HELD_BUILD)) : build;
    }
}
