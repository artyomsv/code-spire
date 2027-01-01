package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.SlotCountTest.REPOSITORY;
import static dev.codespire.orchestrator.work.SlotCountTest.RUN;
import static dev.codespire.orchestrator.work.SlotCountTest.count;
import static dev.codespire.orchestrator.work.SlotCountTest.holds;
import static dev.codespire.orchestrator.work.SlotCountTest.load;
import static dev.codespire.orchestrator.work.SlotCountTest.open;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.orchestrator.work.SlotCount.Holder;
import dev.codespire.orchestrator.work.SlotCount.Listing;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The slots of each host, when a finished build can be read on some hosts only. */
class SlotCountHostTest {

    private static final String A = "test:TEST-a";

    private static final String B = "test:TEST-b";

    private static final String NEXT = "TEST-next";

    private static Worker on(String host, String id, int slots, int partition, Listing... listings) {
        return new Worker(id, slots, SlotCountTest.NOW.minusSeconds(1), false, List.of(partition), List.of(listings), host);
    }

    private static Holder finishedAt(String place) {
        return new Holder(RUN, REPOSITORY, 0, false, true, place);
    }

    @Test
    void aFinishedBuildOnADiskKeepsASlotOfItsOwnHost() {
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 1, 0), on(B, "TEST-2", 1, 1)), finishedAt(A));

        assertEquals(1, usage.free());
        assertEquals(0, usage.free(SlotNeeds.of(A)));
        assertEquals(1, usage.free(SlotNeeds.of(B)));
        assertEquals(0, usage.unplaced());
        assertEquals("TEST-2", usage.target(NEXT).workerId(), "a new build does not take the slot of the check");
    }

    private static Worker silent(Worker worker) {
        return new Worker(worker.id(), worker.slots(), SlotCountTest.NOW.minusSeconds(91), false, worker.partitions(), worker.listings(), worker.host());
    }

    private static Worker stopped(String host, String id, Listing... listings) {
        return new Worker(id, 0, SlotCountTest.NOW.minusSeconds(1), true, List.of(), List.of(listings), host);
    }

    /** The containers that it left take nothing of host A. */
    @Test
    void theRunsOfAWorkerThatIsAwayTakeNoSlotOfAnotherHost() {
        for (Worker away : List.of(silent(on(B, "TEST-2", 2, 1, holds("TEST-x"), holds("TEST-y"))), stopped(B, "TEST-2", holds("TEST-x"), holds("TEST-y")))) {
            FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 2, 0), away), open("TEST-x", 1), open("TEST-y", 1));

            assertEquals(2, usage.free());
            assertEquals(2, usage.free(SlotNeeds.of(A)));
            assertEquals(0, usage.unplaced());
            assertEquals(2, usage.byRepository().get(REPOSITORY), "the fair order still counts them");
        }
    }

    @Test
    void theyTakeTheSlotsOfTheOtherWorkerOfTheirHost() {
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 1, 0), stopped(B, "TEST-2", holds("TEST-x")), on(B, "TEST-3", 1, 1)), open("TEST-x", 0));

        assertEquals(1, load(usage, "TEST-3").sent());
        assertEquals(1, usage.free());
        assertEquals(0, usage.free(SlotNeeds.of(B)));
    }

    /** With one host all is as before, and so is it for a worker that does not say its host. */
    @Test
    void theyCountAgainstTheTotalWhenThereIsOneHost() {
        assertEquals(1, count(List.of(on(A, "TEST-1", 1, 0), stopped(A, "TEST-2", holds("TEST-x"))), open("TEST-x", 0)).unplaced());
        assertEquals(1, count(List.of(on(A, "TEST-1", 1, 0), stopped(null, "TEST-2", holds("TEST-x"))), open("TEST-x", 0)).unplaced());
    }

    /** A run that two absent workers of two hosts name can be on each of them. */
    @Test
    void aRunThatTwoHostsNameCountsAgainstTheTotal() {
        FactorySlots.Usage usage = count(List.of(on("test:TEST-c", "TEST-3", 1, 2), stopped(A, "TEST-1", holds("TEST-x")), stopped(B, "TEST-2", holds("TEST-x"))),
                open("TEST-x", 0));

        assertEquals(1, usage.unplaced());
    }

    /** The run and the finished build need two slots there, not one. */
    @Test
    void aLeftRunAndTheThreadOfAFinishedBuildAreTwo() {
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 3, 0, holds(RUN)), stopped(A, "TEST-2", holds("TEST-x")), on(B, "TEST-3", 1, 1)),
                finishedAt(A), open("TEST-x", 0));

        assertEquals(1, load(usage, "TEST-1").room());
        assertEquals(1, usage.free(SlotNeeds.of(A)));
    }

    /** The stored build can go to the other host of its arm, and the one on the disk cannot. */
    @Test
    void aBuildOfOneHostGetsItsSlotBeforeABuildOfTheArm() {
        Holder stored = new Holder("TEST-stored", REPOSITORY, 0, false, true, "test");
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 1, 0), on(B, "TEST-2", 1, 1), on("other:TEST-c", "TEST-3", 1, 2)), stored, finishedAt(A));

        assertEquals(1, load(usage, "TEST-1").reserved());
        assertEquals(1, load(usage, "TEST-2").reserved());
        assertEquals(1, usage.free());
        assertEquals("TEST-3", usage.target(NEXT).workerId());
    }

    /** Any host can take its check, so it keeps a slot of no host. */
    @Test
    void aStoredOneKeepsASlotOfTheTotal() {
        for (String place : new String[] {"test", null}) {
            FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 1, 0), on(B, "TEST-2", 1, 1)), finishedAt(place));

            assertEquals(1, usage.unplaced());
            assertEquals(1, usage.free());
            assertEquals(1, usage.free(SlotNeeds.of(A)));
            assertEquals(1, usage.free(SlotNeeds.of(B)));
        }
    }

    @Test
    void ofABuildWhoseHostIsAwayTheTotalKeepsTheSlot() {
        FactorySlots.Usage usage = count(List.of(on(B, "TEST-2", 2, 1)), finishedAt(A));

        assertEquals(1, usage.unplaced());
        assertEquals(1, usage.free());
        assertEquals(0, usage.free(SlotNeeds.of(A)));
    }

    @Test
    void aHostThatIsFullTakesNothingFromTheOthers() {
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 1, 0, holds("TEST-x")), on(B, "TEST-2", 1, 1)), open("TEST-x", 0), finishedAt(A));

        assertEquals(1, usage.free());
        assertEquals(1, usage.free(SlotNeeds.of(B)));
        assertEquals(0, usage.free(SlotNeeds.of(A)));
    }

    /** The worker still lists the build whose check it keeps a slot for. Its thread and that slot are one. */
    @Test
    void theThreadOfAFinishedBuildAndTheSlotOfItsCheckAreOne() {
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 2, 0, holds(RUN)), on(B, "TEST-2", 1, 1, holds("TEST-x"))),
                finishedAt(A), open("TEST-x", 1));

        assertEquals(1, load(usage, "TEST-1").room());
        assertEquals(1, usage.free(SlotNeeds.of(A)));
        assertEquals("TEST-1", usage.target(NEXT).workerId());
    }

    /** Two workers on one host: the check needs a slot of the host, not of one worker. */
    @Test
    void theOtherWorkerOfTheHostCanKeepTheSlot() {
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 1, 0, holds("TEST-x")), on(A, "TEST-2", 1, 1), on(B, "TEST-3", 1, 2)),
                open("TEST-x", 0), finishedAt(A));

        assertEquals(1, load(usage, "TEST-2").reserved());
        assertEquals("TEST-3", usage.target(NEXT).workerId());
    }

    @Test
    void aRowForAHostGoesThereAlsoWhenAnotherOneHasMoreRoom() {
        FactorySlots.Usage usage = count(List.of(on(A, "TEST-1", 1, 0), on(B, "TEST-2", 4, 1)));

        assertEquals("TEST-1", usage.target(SlotNeeds.of(A), NEXT).workerId());
        assertEquals("TEST-2", usage.target(SlotNeeds.of("test"), NEXT).workerId());
        assertEquals("TEST-2", usage.target(NEXT).workerId());
    }
}
