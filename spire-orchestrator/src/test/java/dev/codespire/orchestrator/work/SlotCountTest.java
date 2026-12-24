package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.work.SlotCount.Holder;
import dev.codespire.orchestrator.work.SlotCount.Listing;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import dev.codespire.orchestrator.work.SlotCount.Workers;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Whose slot is it: one case for each rule of {@link SlotCount}. */
class SlotCountTest {

    private static final Instant NOW = Instant.parse("1970-01-02T00:00:00Z");

    private static final UUID REPOSITORY = new UUID(0, 1);

    private static final String RUN = "TEST-run";

    private static Instant ago(int seconds) {
        return NOW.minusSeconds(seconds);
    }

    private static Worker worker(String id, int slots, List<Integer> partitions, Listing... listings) {
        return new Worker(id, slots, ago(1), false, partitions, List.of(listings));
    }

    private static Worker silent(Worker worker) {
        return new Worker(worker.id(), worker.slots(), ago(91), false, worker.partitions(), worker.listings());
    }

    private static Worker stopped(String id, Listing... listings) {
        return new Worker(id, 0, ago(1), true, List.of(), List.of(listings));
    }

    private static Listing holds(String id) {
        return new Listing(id, true, ago(1));
    }

    private static Listing left(String id, int secondsAgo) {
        return new Listing(id, false, ago(secondsAgo));
    }

    private static Holder open(String id, String dispatchedTo) {
        return new Holder(id, REPOSITORY, dispatchedTo, false, false);
    }

    private static Holder pastTheLimit(String id, String dispatchedTo) {
        return new Holder(id, REPOSITORY, dispatchedTo, true, false);
    }

    private static Holder handover(String id) {
        return new Holder(id, REPOSITORY, null, false, true);
    }

    private static FactorySlots.Usage count(List<Worker> workers, Holder... open) {
        return SlotCount.of(new Workers(workers), List.of(open), NOW);
    }

    private static List<Integer> partitions(int first, int last) {
        return IntStream.rangeClosed(first, last).boxed().toList();
    }

    private static WorkerLoad load(FactorySlots.Usage usage, String worker) {
        return usage.workers().stream().filter(load -> load.workerId().equals(worker)).findFirst().orElseThrow();
    }

    @Test
    void aListedRunCountsAgainstItsWorkerOnly() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of(0), holds(RUN)), worker("TEST-b", 1, List.of(1))),
                open(RUN, null));

        assertEquals(1, load(usage, "TEST-a").listed());
        assertEquals(0, usage.unplaced());
        assertEquals(1, usage.free());
        assertEquals("TEST-b", usage.target(RUN).workerId());
    }

    /** Without the row state nobody would count the thread that it takes. */
    @Test
    void anIdWithoutAnOpenRowStillTakesItsThread() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of(0), holds(RUN))));

        assertEquals(0, usage.free());
        assertEquals(1, usage.inUse());
    }

    @Test
    void theRunsOfADrainingWorkerLeaveTheNewOneFree() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-old", 0, List.of(), holds(RUN)), worker("TEST-new", 1, List.of(0))),
                open(RUN, "TEST-old"));

        assertEquals(1, usage.free());
        assertEquals(0, usage.inUse(), "its slot is not one of the slots on the screen");
        assertEquals(Map.of(REPOSITORY, 1), usage.byRepository(), "the fair order still counts it");
    }

    /** Its containers stay for about ten minutes, and on Kubernetes they fill the quota. */
    @Test
    void theRunsOfAStoppedWorkerKeepTheirSlotUntilTheirRowsClose() {
        List<Worker> workers = List.of(stopped("TEST-old", holds(RUN)), worker("TEST-new", 1, List.of(0)));

        assertEquals(0, count(workers, open(RUN, "TEST-old")).free());
        assertEquals(1, count(workers).free(), "the row closed");
        assertEquals(1, count(workers, pastTheLimit(RUN, "TEST-old")).free());
    }

    @Test
    void theRunsOfASilentWorkerKeepTheirSlotToo() {
        List<Worker> workers = List.of(silent(worker("TEST-old", 1, List.of(0), holds(RUN))), worker("TEST-new", 1, List.of(0)));

        FactorySlots.Usage usage = count(workers, open(RUN, "TEST-old"));
        assertEquals(1, usage.unplaced());
        assertEquals(0, usage.free());
        assertEquals(1, usage.capacity());
        assertEquals(1, count(workers, pastTheLimit(RUN, "TEST-old")).free());
    }

    @Test
    void aRunThatALivingWorkerListsHasNoLimit() {
        assertEquals(0, count(List.of(worker("TEST-a", 1, List.of(0), holds(RUN))), pastTheLimit(RUN, "TEST-a")).free());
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

    /** Else a new build takes the slot of the check that this result makes. */
    @Test
    void aRunThatLeftItsWorkerWaitsForItsResultForTwoMinutes() {
        FactorySlots.Usage before = count(List.of(worker("TEST-a", 1, List.of(0), left(RUN, 119))), open(RUN, "TEST-a"));
        assertEquals(1, before.unplaced());
        assertEquals(0, before.free());
        assertEquals(Map.of(REPOSITORY, 1), before.byRepository());

        FactorySlots.Usage after = count(List.of(worker("TEST-a", 1, List.of(0), left(RUN, 120))), open(RUN, "TEST-a"));
        assertEquals(0, after.unplaced());
        assertEquals(0, load(after, "TEST-a").sent());
        assertEquals(1, after.free());
        assertEquals(Map.of(), after.byRepository());
    }

    /** It ended after more than the hold limit, and its check still has to come. */
    @Test
    void aLongRunWaitsForItsResultToo() {
        assertEquals(0, count(List.of(worker("TEST-a", 1, List.of(0), left(RUN, 1))), pastTheLimit(RUN, "TEST-a")).free());
    }

    @Test
    void aBuildWhoseItemDidNotGoOnKeepsItsSlot() {
        FactorySlots.Usage left = count(List.of(worker("TEST-a", 2, List.of(0), left(RUN, 119))), handover(RUN));
        assertEquals(1, left.unplaced());

        FactorySlots.Usage listed = count(List.of(worker("TEST-a", 2, List.of(0), holds(RUN))), handover(RUN));
        assertEquals(0, listed.unplaced(), "one run, one slot");
        assertEquals(1, listed.free());
    }

    @Test
    void ofTwoWorkersThatListedACheckTheLivingOneCounts() {
        Worker dead = silent(worker("TEST-dead", 1, List.of(), holds(RUN)));

        FactorySlots.Usage taken = count(List.of(dead, worker("TEST-a", 2, List.of(0), holds(RUN))), open(RUN, "TEST-dead"));
        assertEquals(0, taken.unplaced());
        assertEquals(1, taken.free());
    }

    /** The broker gave the command to a second worker, whose claim refused it. The containers of the first one are still there. */
    @Test
    void aRefusedRedeliveryDoesNotHideTheRunOfADeadWorker() {
        Worker dead = new Worker("TEST-dead", 1, ago(500), false, List.of(), List.of(new Listing(RUN, true, ago(500))));
        Worker refused = worker("TEST-a", 1, List.of(0), left(RUN, 200));

        for (List<Worker> workers : List.of(List.of(dead, refused), List.of(refused, dead))) {
            FactorySlots.Usage usage = count(workers, open(RUN, "TEST-dead"));
            assertEquals(1, usage.unplaced());
            assertEquals(0, usage.free());
            assertEquals(1, count(workers).free(), "the row closed");
            assertEquals(1, count(workers, pastTheLimit(RUN, "TEST-dead")).free());
        }
    }

    @Test
    void ofTwoWorkersThatItLeftTheNewerTimeCounts() {
        Worker earlier = worker("TEST-a", 1, List.of(0), left(RUN, 200));
        Worker later = worker("TEST-b", 0, List.of(), left(RUN, 60));

        assertEquals(1, count(List.of(earlier, later), open(RUN, null)).unplaced());
        assertEquals(1, count(List.of(later, earlier), open(RUN, null)).unplaced());
    }

    @Test
    void aFullWorkerDoesNotTakeFromTheRoomOfAnother() {
        FactorySlots.Usage usage = count(List.of(
                worker("TEST-a", 1, List.of(0), holds("TEST-1"), holds("TEST-2"), holds("TEST-3")), worker("TEST-b", 2, List.of(1))));

        assertEquals(2, usage.free());
        assertEquals(new RunTarget("TEST-b", 1), usage.target(RUN));
    }

    @Test
    void aWorkerWithNoPartitionGivesNoSlotsWhileAnotherHasSome() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of(0)), worker("TEST-none", 4, List.of()),
                worker("TEST-old-version", 4, null)));

        assertEquals(1, usage.capacity());
        assertEquals("TEST-a", usage.target(RUN).workerId());
    }

    /** The broker gives the partitions of a dead worker away after 45 s, and its last status counts for 90 s. */
    @Test
    void aPartitionBelongsToTheWorkerThatWasSeenLast() {
        Worker dead = new Worker("TEST-a", 9, ago(50), false, partitions(0, 5), List.of());
        FactorySlots.Usage usage = count(List.of(dead, worker("TEST-b", 1, partitions(0, 11))));

        assertEquals(1, usage.capacity());
        for (int run = 0; run < 50; run++) {
            assertEquals("TEST-b", usage.target("TEST-" + run).workerId());
        }
    }

    @Test
    void aWorkerIsAskedOnItsOwnPartitionsOnly() {
        Worker older = new Worker("TEST-a", 9, ago(50), false, partitions(0, 5), List.of());
        FactorySlots.Usage usage = count(List.of(older, worker("TEST-b", 1, partitions(3, 11))));

        for (int run = 0; run < 50; run++) {
            RunTarget target = usage.target("TEST-" + run);
            assertEquals("TEST-a", target.workerId());
            assertTrue(partitions(0, 2).contains(target.partition()), "the others are read by TEST-b now: " + target);
        }
    }

    @Test
    void withNoSlotFreeTheLeastLoadedWorkerIsTheTarget() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of(0), holds("TEST-1"), holds("TEST-2")),
                worker("TEST-b", 1, List.of(1), holds("TEST-3"))));

        assertEquals(0, usage.free());
        assertEquals(new RunTarget("TEST-b", 1), usage.target(RUN));
    }

    @Test
    void ofTwoEqualWorkersTheFirstIdIsTheTarget() {
        assertEquals("TEST-a", count(List.of(worker("TEST-b", 1, List.of(1)), worker("TEST-a", 1, List.of(0)))).target(RUN).workerId());
    }

    @Test
    void withNoPartitionKnownAllSlotsCountAndTheKeyDecides() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of()), worker("TEST-b", 2, List.of())), open(RUN, null));

        assertEquals(3, usage.capacity());
        assertEquals(2, usage.free());
        assertEquals(RunTarget.BY_KEY, usage.target(RUN));
    }

    /** The arithmetic of the versions before this one. */
    @Test
    void withOldWorkersOnlyTheTotalsAreCompared() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, null), worker("TEST-b", 2, null)),
                open("TEST-1", null), open("TEST-2", null), handover("TEST-3"));

        assertEquals(3, usage.capacity());
        assertEquals(3, usage.inUse());
        assertEquals(0, usage.free());
        assertEquals(RunTarget.BY_KEY, usage.target(RUN));
    }

    @Test
    void withNoWorkerEverKnownThereIsNoGate() {
        FactorySlots.Usage usage = count(List.of(), open(RUN, null));

        assertFalse(usage.isGated());
        assertEquals(1, usage.inUse());
        assertEquals(RunTarget.BY_KEY, usage.target(RUN));
        assertTrue(count(List.of(stopped("TEST-a"))).hasNoWorker());
    }

    @Test
    void aRunWithoutARepositoryIsCounted() {
        FactorySlots.Usage usage = count(List.of(worker("TEST-a", 1, List.of(0))), new Holder(RUN, null, null, false, false));

        assertEquals(0, usage.free());
        assertEquals(1, usage.byRepository().get(null));
    }

    @Test
    void theLimitsAreTheOnesOfTheScreens() {
        assertEquals(Duration.ofSeconds(90), FactorySlots.WORKER_SILENCE);
        assertEquals(Duration.ofMinutes(2), FactorySlots.HANDOVER_LIMIT);
    }
}
