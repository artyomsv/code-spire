package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** One pass of the queue: what it sends, and what it leaves alone. The database and the sends are fakes. */
class FactoryQueueTest {

    private static final Instant NOW = Instant.EPOCH.plus(Duration.ofDays(1));
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);

    private final List<Pending> pending = new ArrayList<>();
    private final List<UUID> withoutCommands = new ArrayList<>();
    /** Every row the pass tried to send, in order. */
    private final List<UUID> tried = new ArrayList<>();
    /** The rows that took a slot. */
    private final List<UUID> sent = new ArrayList<>();
    /** What a claim counts under the lock. */
    private final Map<UUID, Integer> countsOfTheClaim = new HashMap<>();
    /** Every check the pass only refused or answered. */
    private final List<UUID> settled = new ArrayList<>();
    private final Set<UUID> notClaimed = new HashSet<>();
    private final Set<UUID> failing = new HashSet<>();
    /** The rows whose claim finds that the slot is gone. */
    private final Set<UUID> withoutSlot = new HashSet<>();
    private int capacity = 1;
    private boolean isRearmed;
    private int made;

    private UUID waits(Kind kind, UUID repository, int minutes) {
        UUID attempt = new UUID(1, ++made);
        pending.add(new Pending(kind, attempt, repository, NOW.minus(Duration.ofMinutes(minutes))));
        return attempt;
    }

    private boolean send(FactoryTurn turn) {
        UUID attempt = turn.attemptId();
        assertTrue(isRearmed, "a run that is proven never to have started is put back before the pass looks");
        tried.add(attempt);
        if (failing.contains(attempt)) {
            throw new IllegalStateException("TEST failure");
        }
        if (withoutSlot.contains(attempt)) {
            throw new NoFreeSlot();
        }
        if (notClaimed.contains(attempt)) {
            return false;
        }
        if (!turn.isStillFirst().test(countsOfTheClaim)) {
            throw new NoFreeSlot();
        }
        sent.add(attempt);
        pending.stream().filter(row -> attempt.equals(row.attemptId()))
                .forEach(row -> countsOfTheClaim.merge(row.repositoryId(), 1, Integer::sum));
        return true;
    }

    private void settle(UUID check) {
        settled.add(check);
        if (failing.contains(check)) {
            throw new IllegalStateException("TEST failure");
        }
    }

    private void pass() {
        FactoryQueue queue = new FactoryQueue();
        // Each fake overrides every method that a pass reaches; the real ones open a database.
        queue.rows = new FactoryQueueRows() {
            @Override void rearmNeverRan() { isRearmed = true; }
            @Override public List<Pending> pending() { return pending; }
            @Override List<UUID> checksWithoutCommands() { return withoutCommands; }
        };
        queue.slots = new FactorySlots() {
            @Override public Usage usage() { return new Usage(true, capacity, 0, Map.of(), NOW); }
        };
        queue.checks = new WorkVerifyDispatcher() {
            @Override public boolean dispatch(FactoryTurn turn) { return send(turn); }
            @Override void settle(UUID attempt) { FactoryQueueTest.this.settle(attempt); }
        };
        queue.builds = new WorkRunDispatcher() { @Override public boolean dispatch(FactoryTurn turn) { return send(turn); } };
        queue.drafts = new WorkPrepareDispatcher() { @Override public boolean dispatch(FactoryTurn turn) { return send(turn); } };
        queue.pass();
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

    /** The rows behind it would go out of order, also when a slot becomes free a moment later. */
    @Test
    void aClaimThatFindsNoSlotEndsTheSending() {
        capacity = 3;
        UUID first = waits(Kind.CONTINUATION, A, 9);
        waits(Kind.FIRST_BUILD, B, 8);
        UUID check = waits(Kind.CHECK, B, 1);
        UUID later = waits(Kind.CHECK, B, 0);
        withoutSlot.addAll(List.of(first, check));

        pass();

        assertEquals(List.of(check), tried);
        assertEquals(List.of(later), settled);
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

    /** A build and a draft would ask a forge for nothing. A check is only refused or answered, never sent out of order. */
    @Test
    void withNoSlotNothingIsSentAndTheChecksAreSettled() {
        capacity = 0;
        waits(Kind.CONTINUATION, A, 9);
        waits(Kind.FIRST_BUILD, A, 9);
        waits(Kind.DRAFT, A, 121);
        UUID check = waits(Kind.CHECK, A, 1);
        UUID other = waits(Kind.CHECK, B, 0);
        failing.add(check);

        pass();

        assertEquals(List.of(), tried);
        assertEquals(Set.of(check, other), Set.copyOf(settled), "one that fails does not hold back the other");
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

    @Test
    void aCheckWithoutCommandsIsAnsweredWithNoSlotFree() {
        capacity = 0;
        UUID check = new UUID(2, 1);
        withoutCommands.add(check);

        pass();

        assertEquals(List.of(), tried);
        assertEquals(List.of(check), settled);
    }
}
