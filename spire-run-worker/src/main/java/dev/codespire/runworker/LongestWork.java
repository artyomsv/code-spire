package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The longest that any work of this worker may last, from its claim to its answer. A drain must wait that long
 * ({@link DrainTime}), and so must the age of a record that waits for a slot. Every wait with a limit inside a run belongs in
 * here, a configured one with its setting. Two things are left out. A call to Docker or to the database that does not answer
 * has no limit. Each call to the API server has one, and is tried again: a removal can take longer than its window by its
 * last round of calls.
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
            each.add(onTheBuildLane());
        }
        return Collections.max(each);
    }

    /** Only the work that the arm runs: it refuses the rest before a unit exists. */
    Duration onTheBuildLane() {
        List<Duration> each = new ArrayList<>(List.of(Duration.ZERO));
        if (isRun(LaneWork.DRAFT)) {
            each.add(readOnlyRun());
        }
        if (isRun(LaneWork.PUSHING_RUN)) {
            each.add(pushingRun());
        }
        if (isRun(LaneWork.HELD_BUILD)) {
            each.add(heldBuild());
        }
        return Collections.max(each);
    }

    private boolean isRun(LaneWork work) {
        return budget.runtime.refusalOf(work).isEmpty();
    }

    /** A record that is polled while every slot is taken waits for the first free one, so it ages for a whole run. */
    static void verify(Duration longest, RunAckBudget.LaneSettings lane) {
        if (lane.maxAge().compareTo(longest) < 0) {
            throw new IllegalStateException(lane.channel() + " throttled.unprocessed-record-max-age.ms is "
                    + lane.maxAge().toMillis() + " but the longest run of this lane may take " + longest.toSeconds()
                    + "s, with every wait in it: for a check, a build store, the removal of its unit, and the broker"
                    + " (SPIRE_RUN_RESULT_ACK_SECONDS). Set " + variableOf(lane) + " to " + longest.toMillis()
                    + " or more, or lower the limit that you raised.");
        }
    }

    private static String variableOf(RunAckBudget.LaneSettings lane) {
        return "MP_MESSAGING_INCOMING_" + lane.channel().replace('-', '_').toUpperCase(Locale.ROOT)
                + "_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS";
    }

    /** A review, a specification or a plan. Only this worker's memory holds its result, so the wait for the broker counts. */
    Duration readOnlyRun() {
        return budget.reviewBudget().whole().plus(aroundTheUnit(LaneWork.DRAFT))
                .plus(brokerWait.multipliedBy(OBSERVATIONS + RESULTS_OF_A_READ_ONLY_RUN));
    }

    /** A {@code /fix} or a manual run. */
    private Duration pushingRun() {
        return budget.reviewBudget().whole().plus(budget.runtime.publishWindow()).plus(aroundTheUnit(LaneWork.PUSHING_RUN))
                .plus(brokerWait.multipliedBy(OBSERVATIONS + RESULTS_OF_A_PUSHING_RUN));
    }

    /** The look for an image before the unit exists, once in each run ({@link ModelProxyResults#imageMissing}), and the removals. */
    private Duration aroundTheUnit(LaneWork work) {
        return budget.runtime.describeWindow().plus(budget.runtime.removalWindow(work));
    }

    /**
     * It may first wait for the checks of the build it starts from. No wait for its result: that is stored before it is sent,
     * so the next worker can send it.
     */
    private Duration heldBuild() {
        Duration build = budget.buildBudget().whole().plus(aroundTheUnit(LaneWork.HELD_BUILD))
                .plus(brokerWait.multipliedBy(OBSERVATIONS));
        return budget.isHolding() ? build.plus(HeldBuildUsers.LONGEST_WAIT).plus(StoredBuilds.QUESTIONS_OF_A_BUILD) : build;
    }
}
