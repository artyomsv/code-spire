package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.LaneWork;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The ack budget on an arm that publishes after the agent: the build lane alone waits for it. */
class RunAckBudgetPublishTest {

    private final ArmFakeRuntime arm = new ArmFakeRuntime();

    private final RunAckBudget budget = new RunAckBudget();

    private final SignInWorkerFixture.FakeRuntime signIns = new SignInWorkerFixture.FakeRuntime();

    /** Wall clock 1800, hold 420, drain 60 and the 300 s allowance need 2580 s; the publication adds 960. */
    @BeforeEach
    void lanes() {
        arm.holdWindow = Duration.ofSeconds(420);
        arm.drainWindow = Duration.ofSeconds(60);
        arm.publishWindow = Duration.ofSeconds(960);
        budget.buildLane = BuildLaneTest.lane("on");
        budget.runtime = arm;
        budget.signIns = signIns;
        budget.maxWallClockSeconds = 1800;
        budget.maxAgeMs = Duration.ofSeconds(3540).toMillis();
        budget.pollRecords = 1;
        budget.queueSizeFactor = 1;
        budget.reviewMaxAgeMs = Duration.ofSeconds(2580).toMillis();
        budget.reviewPollRecords = 1;
        budget.reviewQueueSizeFactor = 1;
        budget.controlMaxAgeMs = Duration.ofMinutes(15).toMillis();
        budget.controlPollRecords = 1;
        budget.controlQueueSizeFactor = 1;
        budget.signInMaxAgeMs = Duration.ofMinutes(5).toMillis();
        budget.signInPollRecords = 1;
        budget.signInQueueSizeFactor = 1;
    }

    @Test
    void theBuildLaneWaitsForTheLatePublicationAndTheReviewLaneDoesNot() {
        assertDoesNotThrow(() -> budget.check(null));

        budget.maxAgeMs -= 1;
        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains("run-commands-in"), refusal.getMessage());
    }

    /** A permit's record waits on the control channel for the publisher: 960 s and the 300 s allowance. */
    @Test
    void anArmThatHoldsBuildsNeedsTheControlChannelToWaitForAPublication() {
        HeldRunLauncherTest.HeldRuntime holding = new HeldRunLauncherTest.HeldRuntime();
        holding.publishWindow = Duration.ofSeconds(960);
        budget.runtime = holding;
        budget.maxAgeMs = Duration.ofHours(2).toMillis();
        budget.controlMaxAgeMs = Duration.ofSeconds(1260).toMillis();

        assertDoesNotThrow(() -> budget.check(null));

        budget.controlMaxAgeMs -= 1;
        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains(RunAckBudget.CONTROL_CHANNEL), refusal.getMessage());
    }

    /**
     * The gate of a held build may be made twice: 1800 s, the drain of 60 and two times 960. Then what only its longest run
     * has, which is more than the allowance: 240 s for an earlier build's checks and 143 for the build stores.
     */
    @Test
    void aBuildThatIsHeldMayBeGatedTwice() {
        HeldRunLauncherTest.HeldRuntime holding = new HeldRunLauncherTest.HeldRuntime();
        holding.drainWindow = Duration.ofSeconds(60);
        holding.publishWindow = Duration.ofSeconds(960);
        budget.runtime = holding;
        budget.controlMaxAgeMs = Duration.ofSeconds(1260).toMillis();
        budget.maxAgeMs = Duration.ofSeconds(3780 + 240 + 143).toMillis();

        assertDoesNotThrow(() -> budget.check(null));

        budget.maxAgeMs -= 1;
        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains(RunAckBudget.WORK_CHANNEL), refusal.getMessage());
    }

    /** An upload of 660 s after the agent, with the 383 s of the longest build, and a publication of 600 s after the wait of 180 s for a check. */
    @Test
    void anArmThatUploadsAndKeepsNoUnitHasTimeForBoth() {
        budget.runtime = new HeldRunLauncherTest.HeldRuntime() {
            @Override public Duration keepWindow() {
                return Duration.ofSeconds(660);
            }

            @Override public boolean unitOutlivesItsWork() {
                return false;
            }

            @Override public Duration storedPublishWindow() {
                return Duration.ofSeconds(600);
            }

            @Override public Duration drainWindow() {
                return Duration.ofSeconds(60);
            }
        };
        budget.maxAgeMs = Duration.ofSeconds(2520 + 240 + 143).toMillis();
        budget.controlMaxAgeMs = Duration.ofSeconds(1080).toMillis();
        assertDoesNotThrow(() -> budget.check(null));

        budget.controlMaxAgeMs -= 1;
        assertTrue(assertThrows(IllegalStateException.class, () -> budget.check(null)).getMessage()
                .contains(RunAckBudget.CONTROL_CHANNEL));
        budget.controlMaxAgeMs += 1;
        budget.maxAgeMs -= 1;
        assertTrue(assertThrows(IllegalStateException.class, () -> budget.check(null)).getMessage()
                .contains(RunAckBudget.WORK_CHANNEL));
    }

    /** 1800 + 420 + 960 + 60 for a run that pushes, and without the publication for a review. */
    @Test
    void theLongestRunIsThatOfTheLongerLane() {
        assertEquals(Duration.ofSeconds(3240), budget.longestRun());

        budget.buildLane = BuildLaneTest.lane("off");
        assertEquals(Duration.ofSeconds(2280), budget.longestRun());
    }

    /** 60 + 420 + 60 for a review. A sign-in waits 14 minutes for its person, then for its end and three times for the broker. */
    @Test
    void aSignInCanBeLongerThanAnyRun() {
        budget.maxWallClockSeconds = 60;
        budget.buildLane = BuildLaneTest.lane("off");
        signIns.endWindow = Duration.ofSeconds(75);
        budget.resultAckSeconds = 600;

        assertEquals(Duration.ofSeconds(840 + 75 + 3 * 600), budget.longestRun());
    }

    /**
     * The limit numbers of the credential and one result for a review. Two results for a run that pushes: a full one that is
     * refused, and then a short one.
     */
    @Test
    void theWaitsForTheBrokerCount() {
        budget.resultAckSeconds = 100;
        assertEquals(Duration.ofSeconds(3240 + 3 * 100), budget.longestRun());

        budget.buildLane = BuildLaneTest.lane("off");
        assertEquals(Duration.ofSeconds(2280 + 2 * 100), budget.longestRun());
    }

    @Test
    void theRemovalOfAUnitCounts() {
        arm.removals.put(LaneWork.PUSHING_RUN, Duration.ofSeconds(130));
        arm.removals.put(LaneWork.DRAFT, Duration.ofSeconds(120));
        assertEquals(Duration.ofSeconds(3240 + 130), budget.longestRun());

        budget.buildLane = BuildLaneTest.lane("off");
        assertEquals(Duration.ofSeconds(2280 + 120), budget.longestRun());
    }

    @Test
    void theLookForAnImageCountsOnceInEachRun() {
        arm.describeWindow = Duration.ofSeconds(90);
        assertEquals(Duration.ofSeconds(3240 + 90), budget.longestRun());

        budget.buildLane = BuildLaneTest.lane("off");
        assertEquals(Duration.ofSeconds(2280 + 90), budget.longestRun());
    }

    /** Without held builds: one takes as long on this arm, and would hide a run that pushes and forgot the look. */
    @Test
    void aRunThatPushesLooksForItsImageToo() {
        arm.refusals.put(LaneWork.HELD_BUILD, "TEST-holds-no-build");
        arm.describeWindow = Duration.ofSeconds(90);

        assertEquals(Duration.ofSeconds(3240 + 90), budget.longestRun());
    }

    /** The allowance of 300 s covers a review that waits two times 150 s, and a run that pushes three times 100 s. */
    @Test
    void eachRecordAgeMustCoverTheWaitsForTheBroker() {
        budget.resultAckSeconds = 100;
        assertDoesNotThrow(() -> budget.check(null));

        budget.resultAckSeconds = 101;
        assertRefusedFor(RunAckBudget.WORK_CHANNEL);
        budget.maxAgeMs = Duration.ofSeconds(3240 + 3 * 151).toMillis();
        assertDoesNotThrow(() -> budget.check(null));

        budget.resultAckSeconds = 151;
        assertRefusedFor(RunAckBudget.REVIEW_CHANNEL);
        assertRefusedFor("MP_MESSAGING_INCOMING_REVIEW_RUNS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS to 2582000 or more");
    }

    private void assertRefusedFor(String named) {
        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains(named), refusal.getMessage());
        assertTrue(refusal.getMessage().contains("SPIRE_RUN_RESULT_ACK_SECONDS"), refusal.getMessage());
    }

    /** Two times three tries of 15 s with two pauses of 2 s, before the start and after the upload, two single questions and one lookup of a name. */
    @Test
    void theQuestionsToABuildStoreAreAllTheirTries() {
        assertEquals(Duration.ofSeconds(2 * (3 * 15 + 2 * 2) + 3 * 15), StoredBuilds.QUESTIONS_OF_A_BUILD);
    }

    /**
     * 1800 + 2 x 960 + 60. Before it the 3 minutes for an earlier build's checks with the minute of a removal. Then the 143
     * for the build stores, the 90 for its image, the 70 for its own removals, and the 30 for the limit numbers.
     */
    @Test
    void theLongestBuildWaitsForChecksStoresRemovalsAndTheLimitNumbers() {
        HeldRunLauncherTest.HeldRuntime holding = new HeldRunLauncherTest.HeldRuntime();
        holding.drainWindow = Duration.ofSeconds(60);
        holding.publishWindow = Duration.ofSeconds(960);
        budget.runtime = holding;
        holding.describeWindow = Duration.ofSeconds(90);
        holding.removals.put(LaneWork.HELD_BUILD, Duration.ofSeconds(70));
        budget.resultAckSeconds = 30;

        assertEquals(Duration.ofSeconds(4020 + 143 + 90 + 70 + 30), budget.longestRun(), "its result is stored, so that wait does not count");
    }

    @Test
    void anArmThatRefusesPushingRunsPublishesNothingLate() {
        arm.refusals.put(LaneWork.PUSHING_RUN, "TEST-cannot-build");
        budget.maxAgeMs = Duration.ofSeconds(2580).toMillis();

        assertDoesNotThrow(() -> budget.check(null));
    }
}
