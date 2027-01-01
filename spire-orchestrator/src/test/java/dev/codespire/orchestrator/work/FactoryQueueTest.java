package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** One pass of the queue: what it sends, and what it leaves alone. The database and the sends are fakes. */
class FactoryQueueTest extends FactoryQueuePassFixture {

    @Test
    void theScreensAreToldWhatThePassFoundAndThenWhatItLeft() {
        UUID first = waits(Kind.FIRST_BUILD, A, 9);
        UUID second = waits(Kind.FIRST_BUILD, A, 8);

        pass();

        assertEquals(List.of(first, second), found);
        assertEquals(1, sentWhenTold);
    }

    @Test
    void theScreensAreToldAlsoWhenThePassFails() {
        isRearmBroken = true;

        assertThrows(IllegalStateException.class, this::pass);

        assertEquals(0, sentWhenTold);
    }

    /** One slot that becomes free again and again, two repositories and every kind: the line on the screen is what goes. */
    @Test
    void theRowsAreSentInThePlacesThatAreShown() {
        for (Kind kind : Kind.values()) {
            waits(kind, A, 9);
            waits(kind, B, 8);
            waits(kind, A, 7);
            waits(kind, B, 6);
        }
        FactorySlots.Usage full = new FactorySlots.Usage(true, 1, 1, Map.of(new UUID(0, 9), 1), NOW);
        Map<String, FactoryQueueView.Place> shown = FactoryQueueView.Shown.of(full, pending).places();
        List<UUID> line = pending.stream().sorted(Comparator.comparingInt(row -> shown.get(row.workItemId()).position()))
                .map(Pending::attemptId).toList();

        while (!pending.isEmpty()) {
            sent.clear();
            countsOfTheClaim.clear();
            pass();
            assertEquals(1, sent.size(), "one slot is free in each pass");
            order.addAll(sent);
            pending.removeIf(row -> sent.contains(row.attemptId()));
        }

        assertEquals(16, line.size());
        assertEquals(line, order);
    }

    @Test
    void twoFreeSlotsGoToTwoRepositories() {
        capacity = 2;
        UUID a1 = waits(Kind.FIRST_BUILD, A, 9);
        waits(Kind.FIRST_BUILD, A, 8);
        UUID b1 = waits(Kind.FIRST_BUILD, B, 7);

        pass();

        assertEquals(List.of(a1, b1), sent);
    }

    @Test
    void aRowThatCannotBeClaimedDoesNotHoldBackTheNext() {
        UUID first = waits(Kind.FIRST_BUILD, A, 9);
        UUID second = waits(Kind.FIRST_BUILD, A, 8);
        waits(Kind.FIRST_BUILD, A, 7);
        notClaimed.add(first);

        pass();

        assertEquals(List.of(first, second), tried);
    }

    @Test
    void aRowThatFailsDoesNotHoldBackTheNext() {
        UUID first = waits(Kind.CONTINUATION, A, 9);
        UUID second = waits(Kind.DRAFT, A, 8);
        failing.add(first);

        pass();

        assertEquals(List.of(first, second), tried);
    }

    /** The other orchestrator claimed the first row of A after this pass had read its counts: B is next, not A again. */
    @Test
    void aPassWithOldCountsDoesNotSendTheSecondRowOfARepository() {
        capacity = 2;
        UUID a1 = waits(Kind.FIRST_BUILD, A, 9);
        UUID a2 = waits(Kind.FIRST_BUILD, A, 8);
        UUID b1 = waits(Kind.FIRST_BUILD, B, 7);
        notClaimed.add(a1);
        countsOfTheClaim.put(A, 1);

        pass();

        assertEquals(List.of(a1, a2), tried);
        assertEquals(List.of(), sent, "the pass ends; the next one reads the counts again and sends " + b1);
    }

    /** A row that could not be sent costs its repository nothing. */
    @Test
    void aRowThatWasNotSentDoesNotCountForItsRepository() {
        UUID deferred = waits(Kind.DRAFT, A, 9);
        UUID older = waits(Kind.DRAFT, A, 8);
        waits(Kind.DRAFT, B, 7);
        notClaimed.add(deferred);

        pass();

        assertEquals(List.of(deferred, older), tried);
    }

    @Test
    void aCheckTakesTheSlotOfANewBuild() {
        waits(Kind.FIRST_BUILD, B, 9);
        UUID check = waits(Kind.CHECK, A, 1);

        pass();

        assertEquals(List.of(check), tried);
        assertEquals(List.of(), settled);
    }

    /** The checks are not sent apart from the order: a row that waited long enough goes before them. */
    @Test
    void aDraftThatWaitedFourPeriodsGetsTheSlotBeforeANewCheck() {
        UUID draft = waits(Kind.DRAFT, A, 121);
        UUID check = waits(Kind.CHECK, B, 0);

        pass();

        assertEquals(List.of(draft), tried);
        assertEquals(List.of(check), settled);
    }
}
