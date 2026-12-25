package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.SlotCountTest.REPOSITORY;
import static dev.codespire.orchestrator.work.SlotCountTest.RUN;
import static dev.codespire.orchestrator.work.SlotCountTest.count;
import static dev.codespire.orchestrator.work.SlotCountTest.handover;
import static dev.codespire.orchestrator.work.SlotCountTest.holds;
import static dev.codespire.orchestrator.work.SlotCountTest.left;
import static dev.codespire.orchestrator.work.SlotCountTest.load;
import static dev.codespire.orchestrator.work.SlotCountTest.open;
import static dev.codespire.orchestrator.work.SlotCountTest.pastTheLimit;
import static dev.codespire.orchestrator.work.SlotCountTest.stopped;
import static dev.codespire.orchestrator.work.SlotCountTest.worker;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.work.SlotCount.Holder;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which commands count as on their way to a worker, and which ones count against the total only. */
class SlotCountPlaceTest {

    /** Nobody names a partition then, so only its 0 slots keep it out. */
    @Test
    void aDrainingWorkerThatIsAloneIsNoWorkerThatTakesWork() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-old", 0, List.of(), holds(RUN))), open(RUN, "TEST-old"));

        assertEquals(List.of(), usage.workers());
        assertEquals(0, usage.inUse(), "its slot is not one of the slots on the screen");
        assertEquals(0, usage.free());
    }

    /** The run worker of today names no partition when it says 0 slots. One that does must not take it from the others. */
    @Test
    void aWorkerWithoutSlotsTakesNoPartitionFromOneThatHasSome() {
        Worker seenLast = new Worker("TEST-old", 0, SlotCountTest.NOW, false, List.of(0), List.of());

        FactorySlots.Usage usage = count(List.of(seenLast, worker("TEST-new", 1, List.of(0))));

        assertEquals(1, usage.capacity());
        assertEquals(new RunTarget("TEST-new", 0), usage.target(RUN));
    }

    @Test
    void aRunOnItsWayCountsAgainstTheWorkerItWasSentTo() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of(0)), worker("TEST-b", 1, List.of(1))), open(RUN, "TEST-a"));

        assertEquals(1, load(usage, "TEST-a").sent());
        assertEquals(0, usage.unplaced());
        assertEquals("TEST-b", usage.target(RUN).workerId());
        assertEquals(2, count(List.of(worker("TEST-a", 1, List.of(0)), worker("TEST-b", 1, List.of(1))),
                pastTheLimit(RUN, "TEST-a")).free());
    }

    @Test
    void aRunThatNobodyCanPlaceCountsAgainstTheTotal() {
        List<Worker> workers = List.of(worker("TEST-a", 1, List.of(0)), worker("TEST-drains", 0, List.of()),
                worker("TEST-lost-them", 1, List.of()));

        assertEquals(1, count(workers, open(RUN, null)).unplaced(), "sent by key");
        assertEquals(1, count(workers, open(RUN, "TEST-gone")).unplaced());
        assertEquals(1, count(workers, open(RUN, "TEST-drains")).unplaced());
        assertEquals(1, count(workers, open(RUN, "TEST-lost-them")).unplaced());
        assertEquals(0, count(workers, open(RUN, null)).free());
        assertEquals(1, count(workers, pastTheLimit(RUN, null)).free());
    }

    /** The build was too short for a status. It is done, so it is not on its way to its worker any more. */
    @Test
    void aFinishedBuildThatNoWorkerListedIsNotOnItsWay() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of(0)), worker("TEST-b", 1, List.of(1))),
                new Holder(RUN, REPOSITORY, "TEST-a", false, true));

        assertEquals(1, usage.unplaced());
        assertEquals(0, load(usage, "TEST-a").sent());
    }

    /** Its result came late: the two minutes for its item count from the result, not from the time it left its worker. */
    @Test
    void aFinishedBuildKeepsItsSlotWhenItLeftItsWorkerLongAgo() {
        assertEquals(1, count(List.of(worker("TEST-a", 1, List.of(0), left(RUN, 300))), handover(RUN)).unplaced());
    }

    /** The broker gave its partition away after 45 s, so for the next 45 s the new worker is asked while the old status still counts. */
    @Test
    void theRunOfAKilledWorkerKeepsItsSlotBeforeTheWorkerIsSilent() {
        Worker killed = new Worker("TEST-killed", 1, SlotCountTest.NOW.minusSeconds(50), false, List.of(0), List.of(holds(RUN)));
        List<Worker> workers = List.of(killed, worker("TEST-new", 1, List.of(0)));

        FactorySlots.Usage usage = count(workers, open(RUN, "TEST-killed"));

        assertEquals(1, usage.unplaced());
        assertEquals(0, usage.free());
        assertEquals(1, count(workers).free(), "the row closed");
    }

    /** It works on, so its run is its own, also after the hold limit. */
    @Test
    void theRunOfAWorkerThatSaysItReadsNoPartitionStaysItsOwn() {
        List<Worker> workers = List.of(worker("TEST-lost-them", 1, List.of(), holds(RUN)), worker("TEST-new", 1, List.of(0)));

        FactorySlots.Usage usage = count(workers, open(RUN, "TEST-lost-them"));

        assertEquals(0, usage.unplaced());
        assertEquals(1, usage.free());
    }

    /** The broker gave the partition to a worker that took the command and died. The worker it was sent to never had it. */
    @Test
    void aRunThatADeadWorkerTookIsNotOnItsWayToTheOneItWasSentTo() {
        FactorySlots.Usage usage = count(List.of(stopped("TEST-dead", holds(RUN)), worker("TEST-a", 1, List.of(0)),
                worker("TEST-b", 1, List.of(1))), open(RUN, "TEST-a"));

        assertEquals(1, usage.unplaced());
        assertEquals(0, load(usage, "TEST-a").sent());
    }
}
