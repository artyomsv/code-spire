package dev.codespire.contract.work;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Which stops an admin may raise the limits of (artyomsv/code-spire#755). The fixtures allow 5 builds of the plan, 20 steps and 15 repairs. */
class WorkLimitStopTest {
    private static final long ALL_RUNS = 5;
    private static final long ALL_REPAIRS = WorkProgress.REPAIRS_PER_ITEM;
    private static final String CHANGED = "policy_changed_before_dispatch";
    private final WorkReviewFixDecisionTest review = new WorkReviewFixDecisionTest();
    private final WorkLandFixDecisionTest land = new WorkLandFixDecisionTest();

    private static WorkItemEvent used(WorkItemEvent item, long runs, long steps) {
        return WorkItemRepairsTest.counted(item, runs, steps, item.progress().repairs());
    }

    private static WorkItemEvent repaired(WorkItemEvent item, long repairs) {
        return WorkItemRepairsTest.counted(item, item.progress().runs(), item.progress().steps(), repairs);
    }

    private static WorkItemEvent stopped(WorkItemEvent item, String reason) {
        return WorkItemLifecycle.state(item, "stopped", reason, "WORK_ITEM_REFUSED", null, item.progress().reserve(false));
    }

    private static WorkItemEvent handed(WorkItemEvent item, String reason) {
        return WorkReviewFixLifecycle.handed(item, reason, item.progress().execution());
    }

    /** A review fix whose build is the last of {@code repairs}, stopped for {@code reason} and handed over. */
    private List<WorkItemEvent> stoppedFix(long repairs, String reason) {
        return stoppedFix(repaired(review.atReview("auto"), repairs - 1), reason);
    }

    private List<WorkItemEvent> stoppedFix(WorkItemEvent reviewed, String reason) {
        List<WorkItemEvent> history = new ArrayList<>(review.fixingOn(reviewed, "c".repeat(40)));
        WorkItemEvent stop = stopped(history.getLast(), reason);
        WorkItemEvent handed = WorkReviewFixLifecycle.stopped(history, stop, execution -> false);
        history.add(stop);
        history.add(handed);
        return history;
    }

    private static List<WorkItemEvent> with(List<WorkItemEvent> history, WorkItemEvent... later) {
        List<WorkItemEvent> all = new ArrayList<>(history);
        all.addAll(List.of(later));
        return all;
    }

    @Test
    void aStoppedPhaseIsALimitStop() {
        WorkItemEvent ready = review.before(used(review.atReview("auto"), ALL_RUNS, 0), "build");
        WorkItemEvent stop = review.enter(ready, WorkItemLifecycle.EntryMode.ORDINARY);
        WorkLimitStop expected = new WorkLimitStop(WorkLimitStop.Kind.PHASE, "maxRunsPerItem");

        assertEquals(expected, WorkLimitStop.of(List.of(ready, stop), false));
        assertEquals(expected, WorkLimitStop.of(List.of(ready, stop, stop.withMilestone("POLICY_OBSERVED")), false));
        assertNull(WorkLimitStop.of(List.of(ready, stopped(ready, "gate_rejected")), false), "stopped by a person");
        assertNull(WorkLimitStop.of(List.of(ready), false), "not stopped");
        assertNull(WorkLimitStop.of(List.of(), false));
    }

    @Test
    void aHandedLimitIsAReviewStop() {
        WorkItemEvent item = repaired(review.atReview("auto"), ALL_REPAIRS);
        for (String reason : List.of("review_fix_item_limit_reached", "review_fix_conflict_limit_reached"))
            assertEquals(new WorkLimitStop(WorkLimitStop.Kind.REVIEW, "maxRepairsPerItem"),
                    WorkLimitStop.of(List.of(item, handed(item, reason)), false), reason);
        assertNull(WorkLimitStop.of(List.of(item, handed(item, "review_fix_findings_left")), false), "handed over for another reason");
    }

    @Test
    void aFixStoppedAtALimitIsAReviewStop() {
        WorkLimitStop expected = new WorkLimitStop(WorkLimitStop.Kind.REVIEW, "maxRepairsPerItem");
        for (String reason : List.of("policy_cap_reached", CHANGED)) {
            List<WorkItemEvent> history = stoppedFix(ALL_REPAIRS, reason);
            assertEquals("review_fix_stopped", history.getLast().reason());
            assertEquals(expected, WorkLimitStop.of(history, false), reason);
            assertEquals(expected, WorkLimitStop.of(with(history, history.getLast().withMilestone("POLICY_OBSERVED")), false),
                    reason + ", then a policy save");
            List<WorkItemEvent> clamped = new ArrayList<>(history);
            clamped.add(history.size() - 1, history.getLast().withMilestone("POLICY_CLAMPED"));
            assertEquals(expected, WorkLimitStop.of(clamped, false), reason + ", clamped with the hand-off");
        }
    }

    @Test
    void aCancelledFixIsNoLimitStop() {
        List<WorkItemEvent> building = review.fixingOn(repaired(review.atReview("auto"), ALL_REPAIRS - 1), "c".repeat(40)).subList(0, 3);
        List<WorkItemEvent> cancelled = with(building, handed(building.getLast(), "review_fix_stopped"));

        assertEquals(ALL_REPAIRS, cancelled.getLast().progress().repairs());
        assertNull(WorkLimitStop.of(cancelled, false));
        assertNull(WorkLimitStop.of(with(stoppedFix(ALL_REPAIRS, CHANGED), cancelled.toArray(WorkItemEvent[]::new)), false),
                "an earlier fix that stopped at a limit does not count");
    }

    @Test
    void aStoppedFixWithFreeLimitsIsNoLimitStop() {
        assertNull(WorkLimitStop.of(stoppedFix(ALL_REPAIRS - 1, CHANGED), false));
    }

    @Test
    void checksLeftNeedAReachedLimit() {
        WorkItemEvent full = handed(repaired(review.atReview("auto"), ALL_REPAIRS), "review_fix_checks_left");
        WorkItemEvent free = handed(repaired(review.atReview("auto"), ALL_REPAIRS - 1), "review_fix_checks_left");

        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.CHECKS, "maxRepairsPerItem"), WorkLimitStop.of(List.of(full), true));
        assertNull(WorkLimitStop.of(List.of(free), true));
        assertNull(WorkLimitStop.of(List.of(full), false), "no Recheck may repair the checks");
    }

    @Test
    void aLandLimitIsALandStop() {
        WorkItemEvent item = repaired(land.atLand("auto"), ALL_REPAIRS);

        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.LAND, "maxRepairsPerItem"),
                WorkLimitStop.of(List.of(item, WorkItemLifecycle.landHanded(item, "land_item_limit_reached")), false));
        assertNull(WorkLimitStop.of(List.of(item, WorkItemLifecycle.landHanded(item, "land_fix_attempts_exhausted")), false));
    }

    @Test
    void aLandFixStoppedAtALimitIsALandStop() {
        WorkItemEvent item = repaired(land.atLand("auto"), ALL_REPAIRS);
        WorkItemEvent requested = WorkItemLifecycle.landFixRequested(item, "land_conflict");
        List<WorkItemEvent> before = List.of(item, requested);
        for (String reason : List.of("policy_cap_reached", CHANGED, "verify_stopped_by_operator")) {
            WorkItemEvent stop = stopped(requested, reason);
            WorkItemEvent handed = WorkItemLifecycle.landFixStopped(before, stop);
            assertEquals("land_fix_stopped", handed.reason());
            assertEquals("verify_stopped_by_operator".equals(reason) ? null : new WorkLimitStop(WorkLimitStop.Kind.LAND, "maxRepairsPerItem"),
                    WorkLimitStop.of(with(before, stop, handed), false), reason);
        }
    }

    @Test
    void unknownUsageIsNoLimitStop() {
        WorkItemEvent item = used(review.atReview("auto"), ALL_RUNS, 0);
        WorkItemEvent unknown = WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), item.milestone(), null, item.progress().unknownUsage());

        assertNull(WorkLimitStop.of(List.of(stopped(unknown, "policy_cap_reached")), false));
        assertNull(WorkLimitStop.of(List.of(handed(unknown, "review_fix_item_limit_reached")), false));
        assertNull(WorkLimitStop.of(List.of(handed(unknown, "review_fix_checks_left")), true));
    }

    @Test
    void anOpenGateIsNoLimitStop() {
        WorkItemEvent gated = review.gateOpened(used(review.atReview("auto"), ALL_RUNS, 0), "verify");
        WorkItemEvent stop = WorkItemLifecycle.state(gated, "stopped", "policy_cap_reached", "WORK_ITEM_REFUSED", gated.gate(), gated.progress());

        assertNull(WorkLimitStop.of(List.of(gated, stop), false));
    }

    /** The profile limits were raised back meanwhile: the item still needs the action, and no limit blocks it. */
    @Test
    void aRaisedBackLimitIsNamedNull() {
        WorkItemEvent item = used(review.atReview("auto"), 1, 0);

        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.PHASE, null), WorkLimitStop.of(List.of(stopped(item, "policy_cap_reached")), false));
        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.REVIEW, null),
                WorkLimitStop.of(List.of(item, handed(item, "review_fix_item_limit_reached")), false));
    }

    /** A review runs no build, but the fix after it does, so a review that would only meet the limit again is not free. */
    @Test
    void aCheckOfTheReviewCountsTheNextBuild() {
        WorkItemEvent item = repaired(review.atReview("auto"), ALL_REPAIRS);

        assertEquals("maxRepairsPerItem", WorkLimitStop.reached(item, true));
        assertNull(WorkLimitStop.reached(item, false));
        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.PHASE, "maxRepairsPerItem"),
                WorkLimitStop.of(List.of(item, handed(item, "review_fix_item_limit_reached"), stopped(item, "policy_cap_reached")), false),
                "a review fix holds the pull request");
    }

    /** Which count a grant adds to (artyomsv/code-spire#767). */
    @Test
    void everyStopButOneOfThePlanIsBeforeARepair() {
        WorkItemEvent item = review.atReview("auto");
        List<WorkItemEvent> free = List.of(item);
        List<WorkItemEvent> held = List.of(item, handed(item, "review_fix_item_limit_reached"));

        for (WorkLimitStop.Kind kind : WorkLimitStop.Kind.values()) {
            WorkLimitStop stop = new WorkLimitStop(kind, null);
            assertEquals(kind != WorkLimitStop.Kind.PHASE, stop.beforeRepair(free), kind.name());
            assertTrue(stop.beforeRepair(held), kind.name());
        }
    }

    @Test
    void eachStopNamesTheCountOfItsNextBuild() {
        WorkItemEvent item = repaired(used(review.atReview("auto"), ALL_RUNS, 0), ALL_REPAIRS);
        WorkItemEvent stop = stopped(review.before(item, "build"), "policy_cap_reached");

        assertEquals("maxRunsPerItem", WorkLimitStop.of(List.of(item, stop), false).limit());
        assertEquals("maxRepairsPerItem", WorkLimitStop.of(List.of(item, WorkReviewFixLifecycle.requested(item), stop), false).limit());
    }

    /**
     * An item that waited at a limit before the repairs had their own count (artyomsv/code-spire#767): all its builds are
     * in the runs, so no limit holds it now. A reason that names the limit still offers the action; a stopped fix does not.
     */
    @Test
    void anOlderItemWithAllItsRunsUsedIsFree() {
        WorkItemEvent reviewed = used(review.atReview("auto"), ALL_RUNS, 0);
        for (String reason : List.of("review_fix_item_limit_reached", "review_fix_conflict_limit_reached"))
            assertEquals(new WorkLimitStop(WorkLimitStop.Kind.REVIEW, null), WorkLimitStop.of(List.of(reviewed, handed(reviewed, reason)), false), reason);
        WorkItemEvent landing = used(land.atLand("auto"), ALL_RUNS, 0);
        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.LAND, null),
                WorkLimitStop.of(List.of(landing, WorkItemLifecycle.landHanded(landing, "land_item_limit_reached")), false));

        List<WorkItemEvent> fix = stoppedFix(reviewed, "policy_cap_reached");
        assertEquals("review_fix_stopped", fix.getLast().reason());
        assertNull(WorkLimitStop.of(fix, false));
        List<WorkItemEvent> before = List.of(landing, WorkItemLifecycle.landFixRequested(landing, "land_conflict"));
        WorkItemEvent stop = stopped(before.getLast(), "policy_cap_reached");
        assertNull(WorkLimitStop.of(with(before, stop, WorkItemLifecycle.landFixStopped(before, stop)), false));
    }

    @Test
    void theStepLimitDoesNotHoldAFix() {
        WorkItemEvent item = used(review.atReview("auto"), 1, 20);

        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.REVIEW, null),
                WorkLimitStop.of(List.of(item, handed(item, "review_fix_item_limit_reached")), false));
        assertEquals(new WorkLimitStop(WorkLimitStop.Kind.PHASE, "maxStepsPerPlan"),
                WorkLimitStop.of(List.of(stopped(review.before(item, "build"), "policy_cap_reached")), false));
    }
}
