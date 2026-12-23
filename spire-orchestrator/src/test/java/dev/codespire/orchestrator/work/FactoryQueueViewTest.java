package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import dev.codespire.orchestrator.work.FactoryQueueView.Place;
import dev.codespire.orchestrator.work.FactoryQueueView.Shown;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the screens show of the queue, made from the counts and the rows. */
class FactoryQueueViewTest {

    private static final Instant NOW = Instant.EPOCH.plus(Duration.ofDays(1));
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);

    private int made;

    /** The item that a row belongs to. */
    private record Owner(String item, UUID repository) {
    }

    private Pending row(Kind kind, Owner owner, int minutes) {
        return new Pending(kind, new UUID(1, ++made), owner.item(), owner.repository(), NOW.minus(Duration.ofMinutes(minutes)));
    }

    private static FactorySlots.Usage usage(long capacity, Map<UUID, Integer> inUse) {
        return new FactorySlots.Usage(true, capacity, inUse.values().stream().mapToInt(Integer::intValue).sum(), inUse, NOW);
    }

    private static Place slot(int position, int waiting) {
        return new Place(position, waiting, "waiting_for_slot");
    }

    /** The place counts over every kind and every repository. */
    @Test
    void anItemHasThePlaceThatTheSendingOrderGivesIt() {
        List<Pending> rows = List.of(row(Kind.DRAFT, new Owner("TEST-draft", A), 20), row(Kind.FIRST_BUILD, new Owner("TEST-build-a", A), 9),
                row(Kind.FIRST_BUILD, new Owner("TEST-build-b", B), 1), row(Kind.CHECK, new Owner("TEST-check", A), 0));

        Shown shown = Shown.of(usage(1, Map.of(A, 1)), rows);

        assertEquals(new Shown(1L, 1, 4, Map.of("TEST-check", slot(1, 4), "TEST-build-b", slot(2, 4),
                "TEST-build-a", slot(3, 4), "TEST-draft", slot(4, 4))), shown);
    }

    /** The older row goes second only because its repository has a run at work. */
    @Test
    void aRepositoryWithARunAtWorkGoesBehindTheOther() {
        List<Pending> rows = List.of(row(Kind.FIRST_BUILD, new Owner("TEST-a", A), 9), row(Kind.FIRST_BUILD, new Owner("TEST-b", B), 1));

        assertEquals(Map.of("TEST-b", slot(1, 2), "TEST-a", slot(2, 2)), Shown.of(usage(1, Map.of(A, 1)), rows).places());
    }

    @Test
    void aRowThatFindsAFreeSlotDoesNotWait() {
        List<Pending> rows = List.of(row(Kind.FIRST_BUILD, new Owner("TEST-1", A), 9), row(Kind.FIRST_BUILD, new Owner("TEST-2", A), 8),
                row(Kind.FIRST_BUILD, new Owner("TEST-3", A), 7));

        assertEquals(Map.of("TEST-3", slot(3, 3)), Shown.of(usage(3, Map.of(B, 1)), rows).places());
        assertEquals(Map.of(), Shown.of(usage(9, Map.of()), rows).places(), "more slots than rows");
        assertEquals(Map.of(), Shown.of(usage(Long.MAX_VALUE, Map.of()), rows).places(), "more slots than an int holds");
    }

    /** A {@code /fix} takes no turn, so more can be in use than there are slots. */
    @Test
    void withMoreInUseThanSlotsEveryRowWaits() {
        Shown shown = Shown.of(usage(1, Map.of(A, 3)), List.of(row(Kind.CHECK, new Owner("TEST-1", A), 0)));

        assertEquals(new Shown(1L, 3, 1, Map.of("TEST-1", slot(1, 1))), shown);
    }

    @Test
    void withKnownWorkersAndNoSlotTheReasonIsTheWorker() {
        Shown shown = Shown.of(usage(0, Map.of()), List.of(row(Kind.CHECK, new Owner("TEST-1", A), 0)));

        assertEquals(new Shown(0L, 0, 1, Map.of("TEST-1", new Place(1, 1, "no_run_worker"))), shown);
    }

    @Test
    void whenNoWorkerEverReportedNothingWaitsForASlot() {
        FactorySlots.Usage unknown = new FactorySlots.Usage(false, 0, 2, Map.of(A, 2), NOW);

        Shown shown = Shown.of(unknown, List.of(row(Kind.CHECK, new Owner("TEST-1", A), 0)));

        assertNull(shown.slots());
        assertEquals(new Shown(null, 2, 1, Map.of()), shown);
    }

    /** With one slot free the first row does not wait, so the item does not either, whatever its other row does. */
    @Test
    void anItemWithTwoRowsHasThePlaceOfTheFirst() {
        List<Pending> rows = List.of(row(Kind.FIRST_BUILD, new Owner("TEST-1", A), 9), row(Kind.CHECK, new Owner("TEST-1", A), 0));

        assertEquals(Map.of("TEST-1", slot(1, 2)), Shown.of(usage(1, Map.of(A, 1)), rows).places());
        assertEquals(Map.of(), Shown.of(usage(1, Map.of()), rows).places());
    }
}
