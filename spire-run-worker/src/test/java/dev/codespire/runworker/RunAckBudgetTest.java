package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.interceptor.Interceptor;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The startup refusal that keeps the run channel's three settings honest.
 *
 * <p>Driven with values that match nothing shipped, on purpose: a guard tested only against the
 * configuration it ships with passes whether or not it reads that configuration.
 */
class RunAckBudgetTest {

    private static final Duration WALL_CLOCK = Duration.ofMinutes(30);

    /** Deliberately not the Docker arm's 300s: the rule is tested, not the shipped number. */
    private static final Duration DRAIN = Duration.ofMinutes(5);

    @Test
    void acceptsAThresholdThatOutlivesARunItsDrainAndItsAck() {
        assertDoesNotThrow(() -> RunAckBudget.verify(WALL_CLOCK, DRAIN, Duration.ofMinutes(41), 1, 1));
    }

    @Test
    void theDrainWindowIsPartOfTheBudget() {
        // The handler holds the channel for wall clock + the publisher's drain + the ack. The drain
        // went 30s to 300s and a guard of wallClock + 5min accepted a threshold it no longer
        // covered: 36 minutes here was "safe" and now leaves the publisher 4 minutes short.
        IllegalStateException refusal = assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verify(WALL_CLOCK, DRAIN, Duration.ofMinutes(36), 1, 1));
        assertTrue(refusal.getMessage().contains("drain"), refusal.getMessage());
    }

    /**
     * The drain is the ARM's number, read through the SPI at startup. A constant of the budget's
     * own — the shape this replaced, which also named the Docker class in a core module — passes
     * every test above and drifts the first time an arm changes its window.
     */
    @Test
    void theDrainComesFromTheRuntimeArm() {
        ArmFakeRuntime arm = new ArmFakeRuntime();
        arm.drainWindow = Duration.ofMinutes(20);
        RunAckBudget budget = new RunAckBudget();
        budget.buildLane = BuildLaneTest.lane("on");
        budget.runtime = arm;
        budget.maxWallClockSeconds = WALL_CLOCK.toSeconds();
        budget.maxAgeMs = Duration.ofMinutes(41).toMillis();   // enough for a 5-minute drain, not 20
        budget.pollRecords = 1;
        budget.queueSizeFactor = 1;

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("1200s drain"), refusal.getMessage());
    }

    /**
     * The connector's own default, and the number the earlier version of this channel ran with:
     * the first run past a minute would have killed the consumer.
     */
    @Test
    void refusesTheConnectorsDefaultThreshold() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verify(WALL_CLOCK, DRAIN, Duration.ofMillis(RunAckBudget.DEFAULT_MAX_AGE_MS), 1, 1));
        assertTrue(refused.getMessage().contains("unprocessed-record-max-age"));
    }

    /** Exactly the wall clock is not enough: the ack itself needs room under a slow claim store. */
    @Test
    void refusesAThresholdWithNoRoomForTheAck() {
        assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verify(WALL_CLOCK, DRAIN, WALL_CLOCK, 1, 1));
    }

    /**
     * A prefetched record ages behind the running unit however fast the handler acks. Either
     * setting alone leaves a queue: poll.records bounds a poll, the queue factor bounds what is
     * held between polls, and the review worker's own comment records that the first does not
     * cover the second.
     */
    @Test
    void refusesAnyPrefetchQueue() {
        assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verify(WALL_CLOCK, DRAIN, Duration.ofHours(2), RunAckBudget.DEFAULT_POLL_RECORDS, 1));
        assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verify(WALL_CLOCK, DRAIN, Duration.ofHours(2), 1, RunAckBudget.DEFAULT_QUEUE_FACTOR));
    }

    /**
     * The control channel needs the same guard for a different reason.
     *
     * <p>It shipped declaring only its topic, group and offset reset, so it inherited the same
     * 60-second default the work channel was explicitly raised from -- and its handler is a docker
     * call with no timeout of its own. The moment an operator most needs to cancel runs is when the
     * daemon is wedged, which is exactly when that default would age the record out and fail the
     * channel, ending cancellation for every run.
     */
    @Test
    void refusesAControlChannelLeftOnTheConnectorDefault() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verifyControl(Duration.ofMillis(RunAckBudget.DEFAULT_MAX_AGE_MS), 1, 1));

        assertTrue(refused.getMessage().contains("run-control-in"));
    }

    @Test
    void refusesAPrefetchQueueOnTheControlChannelToo() {
        // A prefetched cancel ages behind the one in hand, and the connector fails the channel on
        // the record that ages out -- taking every later cancel with it.
        assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verifyControl(Duration.ofHours(2), RunAckBudget.DEFAULT_POLL_RECORDS, 1));
        assertThrows(IllegalStateException.class,
                () -> RunAckBudget.verifyControl(Duration.ofHours(2), 1, RunAckBudget.DEFAULT_QUEUE_FACTOR));
    }

    /**
     * The review lane holds its record for a review's whole run like the build lane does (harness reviews, step 4), so
     * the same wall clock + drain + allowance rule applies to {@code review-runs-in}. Every other setting here is valid,
     * so only the review lane's threshold can be what is refused.
     */
    @Test
    void theReviewLaneMustOutliveItsLongestRun() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = WALL_CLOCK.toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("review-runs-in"), refusal.getMessage());

        budget.reviewMaxAgeMs = Duration.ofMinutes(41).toMillis();
        assertDoesNotThrow(() -> budget.check(null), "a threshold that outlives a run, its drain and its ack is enough");
    }

    /** A prefetched review ages behind the one in hand exactly as a build does. */
    @Test
    void theReviewLaneMayNotPrefetch() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = Duration.ofMinutes(41).toMillis();
        budget.reviewPollRecords = RunAckBudget.DEFAULT_POLL_RECORDS;
        budget.reviewQueueSizeFactor = 1;

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("review-runs-in"), refusal.getMessage());
    }

    private static RunAckBudget budgetWithValidBuildAndControlLanes() {
        ArmFakeRuntime arm = new ArmFakeRuntime();
        arm.drainWindow = DRAIN;
        RunAckBudget budget = new RunAckBudget();
        budget.buildLane = BuildLaneTest.lane("on");
        budget.runtime = arm;
        budget.maxWallClockSeconds = WALL_CLOCK.toSeconds();
        budget.maxAgeMs = Duration.ofMinutes(41).toMillis();
        budget.pollRecords = 1;
        budget.queueSizeFactor = 1;
        budget.controlMaxAgeMs = Duration.ofMinutes(15).toMillis();
        budget.controlPollRecords = 1;
        budget.controlQueueSizeFactor = 1;
        budget.signInMaxAgeMs = Duration.ofMinutes(5).toMillis();
        budget.signInPollRecords = 1;
        budget.signInQueueSizeFactor = 1;
        return budget;
    }

    /**
     * The sign-in channel once held its record for a whole sign-in on the connector's 60s default, and the channel
     * failed (2026-12-01). A deleted threshold line must refuse startup; every other lane here is valid, so only the
     * sign-in lane can be what is refused.
     */
    @Test
    void refusesAMissingSignInThreshold() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = Duration.ofMinutes(41).toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;
        budget.signInMaxAgeMs = RunAckBudget.DEFAULT_MAX_AGE_MS;

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("harness-sign-in-commands-in"), refusal.getMessage());

        budget.signInMaxAgeMs = Duration.ofMinutes(5).toMillis();
        assertDoesNotThrow(() -> budget.check(null), "the shipped five minutes is the floor");
    }

    /** A prefetched sign-in command ages behind the one in hand like any other record. */
    @Test
    void refusesAPrefetchQueueOnTheSignInChannel() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = Duration.ofMinutes(41).toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;
        budget.signInQueueSizeFactor = RunAckBudget.DEFAULT_QUEUE_FACTOR;

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("harness-sign-in-commands-in"), refusal.getMessage());
    }

    @Test
    void acceptsTheShippedControlSettings() {
        // The half that keeps the guard from being unconditional.
        RunAckBudget.verifyControl(Duration.ofMinutes(15), 1, 1);
    }

    /**
     * The cluster arm holds a run beyond its wall clock while it starts both pods and while salvage waits out a pod
     * deadline that includes the init timeout. A threshold that covers the wall clock, the drain and the ack only is
     * short by exactly that, so the hold is refused; with the hold added the same lane starts.
     */
    @Test
    void theArmsHoldWindowIsPartOfTheBudget() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = Duration.ofMinutes(41).toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;
        ((ArmFakeRuntime) budget.runtime).holdWindow = Duration.ofMinutes(7);

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("420s for the runtime to start and salvage"), refusal.getMessage());

        budget.maxAgeMs = Duration.ofMinutes(48).toMillis();
        budget.reviewMaxAgeMs = Duration.ofMinutes(48).toMillis();
        assertDoesNotThrow(() -> budget.check(null));
    }

    /**
     * An arm that refuses every build-lane command before any unit exists never holds that lane for a unit's start or
     * salvage, so its hold is not added there: the work lane keeps the Docker budget, and only the review lane grows.
     */
    @Test
    void anArmThatRefusesTheBuildLaneAddsNoHoldToIt() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = Duration.ofMinutes(48).toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;
        ArmFakeRuntime arm = (ArmFakeRuntime) budget.runtime;
        arm.holdWindow = Duration.ofMinutes(7);
        for (LaneWork work : LaneWork.values()) {
            arm.refusals.put(work, "TEST-reviews-only");
        }

        assertDoesNotThrow(() -> budget.check(null), "the 41-minute work lane was refused for a hold it never has");

        budget.reviewMaxAgeMs = Duration.ofMinutes(41).toMillis();
        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("review-runs-in"), refusal.getMessage());
    }

    /** A worker that does not read the build lane has no record there to age. */
    @Test
    void aBuildLaneThisWorkerDoesNotServeIsNotChecked() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = Duration.ofMinutes(48).toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;
        budget.maxAgeMs = Duration.ofMinutes(1).toMillis();

        assertThrows(IllegalStateException.class, () -> budget.check(null), "guards the guard: too short for a run");

        budget.buildLane = BuildLaneTest.lane("off");
        assertDoesNotThrow(() -> budget.check(null));
    }

    /** One kind of work the arm runs is enough: a draft there waits for its pods on the build lane's record. */
    @Test
    void anArmThatRunsDraftsAddsItsHoldToTheBuildLane() {
        RunAckBudget budget = budgetWithValidBuildAndControlLanes();
        budget.reviewMaxAgeMs = Duration.ofMinutes(48).toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;
        ArmFakeRuntime arm = (ArmFakeRuntime) budget.runtime;
        arm.holdWindow = Duration.ofMinutes(7);
        arm.refusals.put(LaneWork.PUSHING_RUN, "TEST-cannot-build");
        arm.refusals.put(LaneWork.HELD_BUILD, "TEST-cannot-build");

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));

        assertTrue(refusal.getMessage().contains("run-commands-in"), refusal.getMessage());
    }

    @Test
    void aWorkerThatIsRefusedHasTakenNoRun() throws NoSuchMethodException {
        Priority priority = RunAckBudget.class.getDeclaredMethod("check", StartupEvent.class).getParameters()[0]
                .getAnnotation(Priority.class);

        assertTrue(priority.value() < Interceptor.Priority.LIBRARY_BEFORE);
    }
}
