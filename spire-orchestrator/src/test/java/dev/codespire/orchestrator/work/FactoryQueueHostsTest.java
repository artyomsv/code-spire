package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.SlotCountTest.holds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import dev.codespire.orchestrator.work.SlotCount.Holder;
import dev.codespire.orchestrator.work.SlotCount.Listing;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import dev.codespire.orchestrator.work.SlotCount.Workers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** One pass of the queue with workers on several hosts. The counts are real; the database and the sends are fakes. */
class FactoryQueueHostsTest {

    private static final String A = "test:TEST-a";

    private static final String B = "test:TEST-b";

    private static final UUID REPOSITORY = new UUID(0, 1);

    private static final KnownPartitions TOPIC = new KnownPartitions(8);

    private List<Worker> workers = List.of();
    private final List<Pending> pending = new ArrayList<>();
    /** What was sent and is open, as the next claim counts it. */
    private final List<Holder> open = new ArrayList<>();
    private final List<UUID> tried = new ArrayList<>();
    private final List<UUID> settled = new ArrayList<>();
    /** The rows whose claim finds no room, although the pass saw some. */
    private final Set<UUID> withoutRoom = new HashSet<>();
    /** Each row that was sent, with the worker that got it. */
    private final List<String> sent = new ArrayList<>();
    private int made;
    /** What happens while a claim asks the tracker and the forge. */
    private Runnable duringTheClaim = () -> { };

    private static Worker worker(String id, String host, int slots, int partition, Listing... listings) {
        return new Worker(id, slots, SlotCountTest.NOW.minusSeconds(1), false, List.of(partition), List.of(listings), host);
    }

    /** One that can make the images of a check with tools. */
    private static Worker maker(String id, int slots, int partition, Listing... listings) {
        return new Worker(id, slots, SlotCountTest.NOW.minusSeconds(1), false, List.of(partition), List.of(listings), A, true);
    }

    private UUID waits(Kind kind, String place, int minutes) {
        return waits(kind, SlotNeeds.of(place), minutes);
    }

    private UUID waits(Kind kind, SlotNeeds needs, int minutes) {
        UUID attempt = new UUID(1, ++made);
        pending.add(new Pending(kind, attempt, "TEST-item-" + made, REPOSITORY, SlotCountTest.NOW.minus(Duration.ofMinutes(minutes)), needs));
        return attempt;
    }

    private FactoryQueueView.Found now() {
        return new FactoryQueueView.Found(SlotCount.of(new Workers(workers).within(TOPIC), open, SlotCountTest.NOW), List.copyOf(pending));
    }

    /** What a claim does under the lock ({@code FactorySlots.requireFree}), without a database. */
    private boolean send(FactoryTurn turn) {
        UUID attempt = turn.attemptId();
        tried.add(attempt);
        duringTheClaim.run();
        FactoryQueueView.Found now = now();
        if (now.usage().free() == 0) {
            throw new NoFreeSlot();
        }
        if (withoutRoom.contains(attempt) || now.usage().free(turn.needs()) == 0) {
            throw new NoRoomOnItsHost();
        }
        if (!turn.isStillFirst().test(now)) {
            throw new NoFreeSlot();
        }
        RunTarget target = TOPIC.target(now.usage().besides(now.pending()), turn.needs(), attempt.toString());
        open.add(new Holder(attempt.toString(), REPOSITORY, target.partition(), false, false));
        pending.removeIf(row -> attempt.equals(row.attemptId()));
        sent.add(attempt.getLeastSignificantBits() + " to " + target.workerId());
        return true;
    }

    private void pass() {
        FactoryQueue queue = new FactoryQueue();
        queue.topic = TestTopics.of(TOPIC);
        // Each fake overrides every method that a pass reaches; the real ones open a database.
        queue.rows = new FactoryQueueRows() {
            @Override void rearmNeverRan() { }
            @Override List<UUID> checksWithoutCommands() { return List.of(); }
        };
        queue.starts = new WorkStarts() { @Override void fill() { } };
        queue.hostWait = new WorkHostWait() { @Override void pass(FactoryQueueView.Found found) { } };
        queue.view = new FactoryQueueView() { @Override public Found find() { return FactoryQueueHostsTest.this.now(); } };
        queue.checks = new WorkVerifyDispatcher() {
            @Override public boolean dispatch(FactoryTurn turn) { return send(turn); }
            @Override void settle(UUID attempt, FactorySlots.Usage usage) { settled.add(attempt); }
        };
        queue.builds = new WorkRunDispatcher() { @Override public boolean dispatch(FactoryTurn turn) { return send(turn); } };
        queue.drafts = new WorkPrepareDispatcher() { @Override public boolean dispatch(FactoryTurn turn) { return send(turn); } };
        queue.notices = new FactoryQueueNotices() {
            @Override synchronized void found(FactorySlots.Usage usage, Collection<Pending> rows) { }
            @Override synchronized void tell() { }
        };
        queue.pass();
    }

    private void aIsFullAndBIsFree() {
        workers = List.of(worker("TEST-1", A, 1, 0, holds("TEST-x")), worker("TEST-2", B, 1, 1));
        open.add(new Holder("TEST-x", REPOSITORY, 0, false, false));
    }

    @Test
    void aRowWithNoRoomOnItsHostDoesNotHoldBackTheNextOne() {
        aIsFullAndBIsFree();
        UUID waiting = waits(Kind.CONTINUATION, A, 9);
        UUID next = waits(Kind.FIRST_BUILD, (String) null, 1);

        pass();

        assertEquals(List.of(next), tried, "nobody asks the tracker and the forge for " + waiting);
        assertEquals(List.of("2 to TEST-2"), sent);
    }

    private static FactoryQueueView.Place place(int position, int waiting, String reason) {
        return new FactoryQueueView.Place(position, waiting, reason);
    }

    /** Only a row that goes takes a slot from the rows behind it, so the line on the screen says what the pass does. */
    @Test
    void theLineShowsThatOnlyTheRowWithoutRoomWaits() {
        aIsFullAndBIsFree();
        waits(Kind.CONTINUATION, A, 9);
        waits(Kind.FIRST_BUILD, (String) null, 5);

        assertEquals(Map.of("TEST-item-1", place(1, 2, "waiting_for_slot")), now().shown().places());

        waits(Kind.FIRST_BUILD, (String) null, 1);
        assertEquals(Map.of("TEST-item-1", place(1, 3, "waiting_for_slot"), "TEST-item-3", place(3, 3, "waiting_for_slot")),
                now().shown().places(), "host B has one slot");
    }

    /** Two slots are free, one on each host. */
    @Test
    void theLineCountsTheRowsOfEachHost() {
        workers = List.of(worker("TEST-1", A, 1, 0), worker("TEST-2", B, 1, 1));
        waits(Kind.CONTINUATION, A, 9);
        waits(Kind.CONTINUATION, A, 5);

        assertEquals(Map.of("TEST-item-2", place(2, 2, "waiting_for_slot")), now().shown().places());
    }

    @Test
    void theLineSaysThatTheHostIsAwayAndNotFull() {
        workers = List.of(worker("TEST-1", A, 0, 0), worker("TEST-2", B, 1, 1));
        waits(Kind.CONTINUATION, A, 9);
        waits(Kind.FIRST_BUILD, (String) null, 1);

        assertEquals(Map.of("TEST-item-1", place(1, 2, "held_on_another_host")), now().shown().places());

        workers = List.of(worker("TEST-1", A, 0, 0), worker("TEST-2", B, 0, 1));
        assertEquals(Map.of("TEST-item-1", place(1, 2, "no_run_worker"), "TEST-item-2", place(2, 2, "no_run_worker")),
                now().shown().places(), "no host takes work, so the host is not the reason");
    }

    /** A new check of B goes, and the check of A, which cannot, is refused or answered when it is stale. */
    @Test
    void aCheckThatWasPassedByIsSettled() {
        aIsFullAndBIsFree();
        UUID waiting = waits(Kind.CHECK, A, 9);
        waits(Kind.CHECK, B, 1);

        pass();

        assertEquals(List.of("2 to TEST-2"), sent);
        assertEquals(List.of(waiting), settled);
    }

    /** The other orchestrator took the last slot of A after this pass had read its counts. */
    @Test
    void aClaimThatFindsNoRoomOnItsHostLetsThePassGoOn() {
        workers = List.of(worker("TEST-1", A, 1, 0), worker("TEST-2", B, 1, 1));
        UUID first = waits(Kind.CHECK, A, 9);
        UUID second = waits(Kind.CHECK, A, 8);
        UUID other = waits(Kind.CHECK, B, 1);
        withoutRoom.add(first);

        pass();

        assertEquals(List.of(first, other), tried, "the pass does not ask for a slot of A again for " + second);
        assertEquals(List.of("3 to TEST-2"), sent);
    }

    /** The slot of A is for the check that was passed by, and a new build would take it for hours. */
    @Test
    void aRowThatWasPassedByGoesFirstWhenItsHostHasASlotAgain() {
        aIsFullAndBIsFree();
        waits(Kind.CHECK, A, 9);
        waits(Kind.FIRST_BUILD, (String) null, 1);
        duringTheClaim = () -> {
            workers = List.of(worker("TEST-1", A, 1, 0), worker("TEST-2", B, 1, 1));
            open.clear();
        };

        pass();
        assertEquals(List.of(), sent);

        duringTheClaim = () -> { };
        pass();
        assertEquals(List.of("1 to TEST-1", "2 to TEST-2"), sent);
    }

    /** The draft goes first because it waited so long. The check behind it can go to A only. */
    @Test
    void workForAnyHostLeavesTheSlotThatAWaitingRowNeeds() {
        workers = List.of(worker("TEST-1", A, 1, 0), worker("TEST-2", B, 1, 1));
        waits(Kind.DRAFT, (String) null, 121);
        waits(Kind.CHECK, A, 1);

        pass();

        assertEquals(List.of("1 to TEST-2", "2 to TEST-1"), sent);
    }

    /** Its claim knew the host and the row did not. Another row without a host can still go. */
    @Test
    void aRowThatDidNotSayItsHostDoesNotStopTheOtherOnesLikeIt() {
        workers = List.of(worker("TEST-1", A, 1, 0));
        UUID first = waits(Kind.CONTINUATION, (String) null, 9);
        UUID second = waits(Kind.FIRST_BUILD, (String) null, 1);
        withoutRoom.add(first);

        pass();

        assertEquals(List.of(first, second), tried);
        assertEquals(List.of("2 to TEST-1"), sent);
    }

    @Test
    void aRowForAFullHostIsNotFirst() {
        aIsFullAndBIsFree();
        waits(Kind.CHECK, A, 9);
        waits(Kind.FIRST_BUILD, (String) null, 1);
        Pending build = pending.getLast();
        FactoryQueueView.Found found = now();

        assertTrue(new FactoryOrder(found.pending(), found.usage().byRepository(), found.usage().now()).isStillFirst(build, found));
    }

    private static final SlotNeeds TOOLS = new SlotNeeds(A, true);

    @Test
    void aCheckWithToolsGoesToTheWorkerThatMakesImagesAlsoWhenAnotherHasMoreRoom() {
        workers = List.of(worker("TEST-older", A, 5, 0), maker("TEST-maker", 1, 1));
        waits(Kind.CHECK, TOOLS, 1);

        pass();

        assertEquals(List.of("1 to TEST-maker"), sent);
    }

    /** The line on the screen says the same as the pass. */
    @Test
    void aCheckWithToolsWaitsForAFullMakerAndTheRowsBehindItGo() {
        workers = List.of(worker("TEST-older", A, 2, 0), maker("TEST-maker", 1, 1, holds("TEST-x")));
        open.add(new Holder("TEST-x", REPOSITORY, 1, false, false));
        UUID waiting = waits(Kind.CHECK, TOOLS, 9);
        waits(Kind.CHECK, A, 5);
        waits(Kind.FIRST_BUILD, (String) null, 1);
        assertEquals(Map.of("TEST-item-1", place(1, 3, "waiting_for_slot")), now().shown().places());

        pass();

        assertEquals(List.of("2 to TEST-older", "3 to TEST-older"), sent);
        assertEquals(List.of(waiting), settled, "its answer is given there when the maker is gone");
    }

    /** The plain check goes first because it waited longer, and it can go to both. */
    @Test
    void aPlainCheckLeavesTheSlotOfTheMakerToTheCheckWithTools() {
        workers = List.of(worker("TEST-older", A, 1, 0), maker("TEST-maker", 1, 1));
        waits(Kind.CHECK, A, 9);
        waits(Kind.CHECK, TOOLS, 1);

        pass();

        assertEquals(List.of("1 to TEST-older", "2 to TEST-maker"), sent);
    }

    @Test
    void aPlainCheckGoesToAnyWorker() {
        workers = List.of(worker("TEST-older", A, 1, 0), maker("TEST-maker", 1, 1));
        waits(Kind.CHECK, A, 9);
        waits(Kind.CHECK, A, 1);

        pass();

        assertEquals(2, sent.size());
    }

    private List<String> sentTo(List<Worker> to, String... places) {
        workers = to;
        pending.clear();
        open.clear();
        sent.clear();
        made = 0;
        Kind[] kinds = Kind.values();
        for (int n = 0; n < 8; n++) {
            waits(kinds[n % kinds.length], places[n % places.length], 9 + n);
        }
        pass();
        return List.copyOf(sent);
    }

    private static List<Worker> three(String first, String second, String third) {
        return List.of(worker("TEST-1", first, 2, 0), worker("TEST-2", second, 1, 1), worker("TEST-3", third, 2, 2));
    }

    @Test
    void withOneHostTheOrderIsAsBefore() {
        List<String> before = sentTo(List.of(worker("TEST-1", null, 3, 0)), new String[] {null});

        assertEquals(3, before.size());
        assertEquals(before, sentTo(List.of(worker("TEST-1", A, 3, 0)), A, null, "test"));
    }

    /** Every worker of one run namespace names the same host. */
    @Test
    void withSeveralWorkersOnOneHostTheOrderIsAsBefore() {
        List<String> before = sentTo(three(null, null, null), new String[] {null});

        assertEquals(5, before.size());
        assertEquals(before, sentTo(three(A, A, A), A, null, "test"));
    }

    @Test
    void withWorkersOfAnOlderVersionTheOrderIsAsBefore() {
        List<String> before = sentTo(three(null, null, null), new String[] {null});

        assertEquals(before, sentTo(three(null, null, null), A, B, null));
    }
}
