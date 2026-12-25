package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The longest that any work of this worker may last, from its claim to its answer. A drain must wait that long
 * ({@link DrainTime}). A new wait inside a run belongs in here, a configured one with its setting.
 *
 * <p>Two waits are not counted: the removal or parking of a run's pods before its result (2 minutes at most), and the
 * questions to a build store (about 2 minutes at most). There is room for them on Kubernetes. The start, the seal and the init
 * of the unit pod are in the sum two times, about 11 minutes each at the defaults: once for the wait until the agent runs,
 * and once in the pod's own deadline. That deadline counts from the pod's start, so the two overlap, unless the cluster
 * schedules the pod late.
 */
final class LongestWork {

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
        each.add(readOnlyRun().plus(brokerWait));
        if (budget.buildLane.isOn()) {
            each.add(readOnlyRun().plus(latePublisher()).plus(brokerWait.multipliedBy(RESULTS_OF_A_PUSHING_RUN)));
            each.add(heldBuild());
        }
        return Collections.max(each);
    }

    /** A review, a specification or a plan. Only this worker's memory holds its result, so the wait for the broker counts. */
    private Duration readOnlyRun() {
        return budget.reviewBudget().whole();
    }

    private Duration latePublisher() {
        return budget.runtime.refusalOf(LaneWork.PUSHING_RUN).isPresent() ? Duration.ZERO : budget.runtime.publishWindow();
    }

    /**
     * It may first wait for the checks of the build it starts from. No wait for the broker: its result is stored before it is
     * sent, so the next worker can send it.
     */
    private Duration heldBuild() {
        return budget.buildBudget().whole().plus(budget.isHolding() ? HeldBuildUsers.LONGEST_WAIT : Duration.ZERO);
    }
}
