package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
    /** Every row the pass tried, in order. */
    private final List<UUID> tried = new ArrayList<>();
    private final Set<UUID> notClaimed = new HashSet<>();
    private final Set<UUID> failing = new HashSet<>();
    private int capacity = 1;
    private boolean isRearmed;
    private int made;

    private UUID waits(Kind kind, UUID repository, int minutes) {
        UUID attempt = new UUID(1, ++made);
        pending.add(new Pending(kind, attempt, repository, NOW.minus(Duration.ofMinutes(minutes))));
        return attempt;
    }

    private boolean send(UUID attempt) {
        assertTrue(isRearmed, "a run that is proven never to have started is put back before the pass looks");
        tried.add(attempt);
        if (failing.contains(attempt)) {
            throw new IllegalStateException("TEST failure");
        }
        return !notClaimed.contains(attempt);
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
        queue.checks = new WorkVerifyDispatcher() { @Override public boolean dispatch(UUID attempt) { return send(attempt); } };
        queue.builds = new WorkRunDispatcher() { @Override public boolean dispatch(UUID attempt) { return send(attempt); } };
        queue.drafts = new WorkPrepareDispatcher() { @Override public boolean dispatch(UUID attempt) { return send(attempt); } };
        queue.pass();
    }

    @Test
    void twoFreeSlotsGoToTwoRepositories() {
        capacity = 2;
        UUID a1 = waits(Kind.FIRST_BUILD, A, 9);
        waits(Kind.FIRST_BUILD, A, 8);
        UUID b1 = waits(Kind.FIRST_BUILD, B, 7);

        pass();

        assertEquals(List.of(a1, b1), tried);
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

    /** A check asks no forge, so each one is tried; a build and a draft would ask one for nothing. */
    @Test
    void withNoSlotOnlyTheChecksAreTried() {
        capacity = 0;
        waits(Kind.CONTINUATION, A, 9);
        waits(Kind.FIRST_BUILD, A, 9);
        waits(Kind.DRAFT, A, 9);
        UUID check = waits(Kind.CHECK, A, 1);
        UUID other = waits(Kind.CHECK, B, 0);
        notClaimed.addAll(List.of(check, other));

        pass();

        assertEquals(List.of(check, other), tried);
    }

    @Test
    void aCheckTakesTheSlotOfANewBuild() {
        waits(Kind.FIRST_BUILD, B, 9);
        UUID check = waits(Kind.CHECK, A, 1);

        pass();

        assertEquals(List.of(check), tried);
    }

    /** The checks are not sent apart from the order: a row that waited long enough goes before them. */
    @Test
    void aDraftThatWaitedFourPeriodsGetsTheSlotBeforeANewCheck() {
        UUID draft = waits(Kind.DRAFT, A, 121);
        UUID check = waits(Kind.CHECK, B, 0);

        pass();

        assertEquals(List.of(draft, check), tried);
    }

    @Test
    void aCheckWithoutCommandsIsAnsweredWithNoSlotFree() {
        capacity = 0;
        UUID check = new UUID(2, 1);
        withoutCommands.add(check);

        pass();

        assertEquals(List.of(check), tried);
    }
}
