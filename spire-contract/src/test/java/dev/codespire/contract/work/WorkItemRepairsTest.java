package dev.codespire.contract.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static dev.codespire.contract.work.WorkItemEventTest.item;
import static dev.codespire.contract.work.WorkItemEventTest.raise;
import static org.junit.jupiter.api.Assertions.*;

/** The repairs of an item have a count and a limit of their own (artyomsv/code-spire#767). */
class WorkItemRepairsTest {
    /** {@code item} with these counts and nothing else changed. */
    static WorkItemEvent counted(WorkItemEvent item, long runs, long steps, long repairs) {
        WorkProgress p = item.progress();
        return withProgress(item, new WorkProgress(p.attemptId(), p.attemptPhase(), p.attemptState(), p.reserved(), p.startedAt(), runs, steps,
                p.wallSeconds(), p.costMillicents(), p.calls(), p.usageUnknown(), p.execution(), repairs));
    }

    private static WorkItemEvent withProgress(WorkItemEvent item, WorkProgress progress) {
        return WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), item.milestone(), item.gate(), progress);
    }

    @Test
    void theRepairsEndAtTheirOwnLimitUntilMoreAreGranted() {
        WorkItemEvent last = counted(item(), 0, 0, 14);
        assertNull(last.repairLimitReached());
        assertEquals(1, last.repairsLeft());

        WorkItemEvent full = counted(item(), 0, 0, 15);
        assertEquals("maxRepairsPerItem", full.repairLimitReached());
        assertEquals(0, full.repairsLeft());
        assertEquals("maxRepairsPerItem", full.raised(raise(5), full.admittedLimits()).repairLimitReached(), "builds of the plan are no repairs");

        WorkItemEvent granted = full.raised(raise(0, 5), full.admittedLimits());
        assertNull(granted.repairLimitReached());
        assertEquals(20, granted.maxRepairs());
        assertEquals(5, granted.repairsLeft());
        assertEquals(0, counted(granted, 0, 0, 21).repairsLeft(), "never negative");
    }

    /** An operator uses a maximum of 0 builds as the brake, so it is named before the repairs. */
    @Test
    void aMaximumOfNoBuildsStopsEveryRepair() {
        WorkItemEvent braked = item(new WorkPolicyLimits(60, 0, 20, 7200, 2_000_000, 40, Set.of()));

        for (WorkItemEvent item : List.of(braked, counted(braked, 0, 0, 15), braked.raised(raise(0, 5), braked.admittedLimits()))) {
            assertEquals("maxRunsPerItem", item.repairLimitReached());
            assertEquals(0, item.repairsLeft());
        }
    }

    @Test
    void thePlanLeavesTheRepairsFree() {
        WorkItemEvent built = counted(item(), 5, 20, 0);

        assertEquals("maxRunsPerItem", built.progress().limitReached(built.policy().limits(), "build"));
        assertNull(built.repairLimitReached());
        assertEquals(15, built.repairsLeft());
    }

    @Test
    void timeCostAndCallsStopARepairToo() {
        WorkItemEvent item = item();
        assertEquals("maxWallClockSeconds", withProgress(item, item.progress().finish(7200, 0, 0)).repairLimitReached());
        assertEquals("maxCostMillicents", withProgress(item, item.progress().finish(0, 2_000_000, 0)).repairLimitReached());
        assertEquals("maxCallsPerItem", withProgress(item, item.progress().finish(0, 0, 40)).repairLimitReached());
        assertEquals("usage_unknown", withProgress(item, item.progress().unknownUsage()).repairLimitReached());
    }

    @Test
    void theLargestGrantOfRepairsDoesNotOverflow() {
        WorkItemEvent granted = counted(item(), 0, 0, 3).raised(raise(0, Long.MAX_VALUE), item().admittedLimits());

        assertEquals(Long.MAX_VALUE, granted.maxRepairs());
        assertEquals(Long.MAX_VALUE - 3, granted.repairsLeft());
        assertNull(granted.repairLimitReached());
    }

    @Test
    void readmissionKeepsTheRepairsAndTheirGrant() {
        WorkItemEvent once = counted(item().raised(raise(0, 5), item().admittedLimits()), 0, 0, 18).readmit();

        for (WorkItemEvent readmitted : List.of(once, once.readmit())) {
            assertEquals(18, readmitted.progress().repairs());
            assertEquals(20, readmitted.maxRepairs());
            assertEquals(2, readmitted.repairsLeft());
        }
    }

    /** The repairs of an older event are in its runs (artyomsv/code-spire#767), so its item gets all 15 in addition. */
    @Test
    void anOlderEventWithoutRepairsReadsAsNone() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent item = counted(item().raised(raise(5, 4), item().admittedLimits()), 3, 1, 2);
        ObjectNode json = mapper.valueToTree(item);
        assertNotNull(((ObjectNode) json.get("progress")).remove("repairs"));
        assertNotNull(((ObjectNode) json.get("raise")).remove("extraRepairs"));

        WorkItemEvent replayed = mapper.treeToValue(json, WorkItemEvent.class);

        assertEquals(counted(item, 3, 1, 0).progress(), replayed.progress());
        assertEquals(5, replayed.extraRuns());
        assertEquals(15, replayed.maxRepairs());
        assertEquals(15, replayed.repairsLeft());
    }
}
