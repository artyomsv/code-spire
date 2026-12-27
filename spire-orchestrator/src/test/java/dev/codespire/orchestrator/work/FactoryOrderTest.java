package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FactoryOrderTest {

    private static final Instant NOW = Instant.EPOCH.plus(Duration.ofDays(1));
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);

    private int made;

    private Pending row(Kind kind, UUID repository, Duration waited) {
        return new Pending(kind, new UUID(1, ++made), "TEST-item-" + made, repository, NOW.minus(waited));
    }

    private static Duration minutes(long minutes) {
        return Duration.ofMinutes(minutes);
    }

    private static List<Pending> order(Map<UUID, Integer> inUse, Pending... rows) {
        return FactoryOrder.of(List.of(rows), inUse, NOW);
    }

    @Test
    void eachKindGoesBeforeTheNext() {
        Pending draft = row(Kind.DRAFT, A, minutes(20));
        Pending first = row(Kind.FIRST_BUILD, A, minutes(15));
        Pending continued = row(Kind.CONTINUATION, A, minutes(10));
        Pending check = row(Kind.CHECK, A, minutes(5));

        assertEquals(List.of(check, continued, first, draft), order(Map.of(), draft, first, continued, check));
    }

    @Test
    void insideAKindTheOldestGoesFirst() {
        Pending newer = row(Kind.FIRST_BUILD, A, minutes(1));
        Pending older = row(Kind.FIRST_BUILD, A, minutes(2));

        assertEquals(List.of(older, newer), order(Map.of(), newer, older));
    }

    /** One sort of the whole list would give both free slots to A. */
    @Test
    void twoRepositoriesTakeTurns() {
        Pending a1 = row(Kind.FIRST_BUILD, A, minutes(9));
        Pending a2 = row(Kind.FIRST_BUILD, A, minutes(8));
        Pending a3 = row(Kind.FIRST_BUILD, A, minutes(7));
        Pending b1 = row(Kind.FIRST_BUILD, B, minutes(6));
        Pending b2 = row(Kind.FIRST_BUILD, B, minutes(5));

        assertEquals(List.of(a1, b1, a2, b2, a3), order(Map.of(), a1, a2, a3, b1, b2));
    }

    @Test
    void aRepositoryWithRunsInUseWaitsForTheOtherOne() {
        Pending a = row(Kind.FIRST_BUILD, A, minutes(9));
        Pending b1 = row(Kind.FIRST_BUILD, B, minutes(6));
        Pending b2 = row(Kind.FIRST_BUILD, B, minutes(5));

        assertEquals(List.of(b1, b2, a), order(Map.of(A, 2), a, b1, b2));
    }

    /** Fairness is inside a rank: a repository with nothing in use does not put its new build before a check. */
    @Test
    void theKindDecidesBeforeTheRepository() {
        Pending check = row(Kind.CHECK, A, minutes(1));
        Pending first = row(Kind.FIRST_BUILD, B, minutes(9));

        assertEquals(List.of(check, first), order(Map.of(A, 5), first, check));
    }

    @Test
    void aRowMovesUpOneRankForEachHalfHour() {
        Pending fresh = row(Kind.CONTINUATION, A, minutes(0));

        Pending early = row(Kind.FIRST_BUILD, B, minutes(29));
        assertEquals(List.of(fresh, early), order(Map.of(), early, fresh));
        Pending due = row(Kind.FIRST_BUILD, B, minutes(30));
        assertEquals(List.of(due, fresh), order(Map.of(B, 0), due, fresh), "the same rank now, and it is older");
    }

    /** There is no highest rank, so nothing waits for ever behind a steady stream of checks. */
    @Test
    void aDraftThatWaitedFourPeriodsGoesBeforeANewCheck() {
        Pending draft = row(Kind.DRAFT, A, minutes(120));
        Pending check = row(Kind.CHECK, B, minutes(0));

        assertEquals(List.of(draft, check), order(Map.of(A, 9), check, draft));
    }

    /** A row that could not be sent costs its repository nothing: the next old row of A still goes before B's newer one. */
    @Test
    void onlyARowThatHoldsASlotCountsForItsRepository() {
        Pending a1 = row(Kind.DRAFT, A, minutes(9));
        Pending a2 = row(Kind.DRAFT, A, minutes(8));
        Pending a3 = row(Kind.DRAFT, A, minutes(7));
        Pending b1 = row(Kind.DRAFT, B, minutes(6));
        FactoryOrder order = new FactoryOrder(List.of(a1, a2, a3, b1), Map.of(), NOW);

        assertEquals(Optional.of(a1), order.next());
        assertEquals(Optional.of(a2), order.next());
        order.holds(a2);
        assertEquals(Optional.of(b1), order.next());
        assertEquals(List.of(a3), order.left());
        assertEquals(Optional.of(a3), order.next());
        assertEquals(Optional.empty(), order.next());
    }

    /** Two orchestrators picked with the same counts, and the other one sent a row of A first. */
    @Test
    void aPickedRowIsCheckedAgainWithNewCounts() {
        Pending a1 = row(Kind.FIRST_BUILD, A, minutes(9));
        Pending b1 = row(Kind.FIRST_BUILD, B, minutes(8));
        FactoryOrder order = new FactoryOrder(List.of(a1, b1), Map.of(), NOW);
        assertEquals(Optional.of(a1), order.next());

        assertTrue(order.isStillFirst(a1, later(Map.of(), a1, b1)));
        assertFalse(order.isStillFirst(a1, later(Map.of(A, 1), a1, b1)));
        assertTrue(order.isStillFirst(a1, later(Map.of(A, 1, B, 1), a1, b1)));

        FactoryOrder ranks = new FactoryOrder(List.of(row(Kind.CHECK, A, minutes(1)), b1), Map.of(), NOW);
        assertTrue(ranks.isStillFirst(ranks.next().orElseThrow(), later(Map.of(A, 9), b1)), "a check goes first whatever A has");
    }

    private static FactoryQueueView.Found later(Map<UUID, Integer> inUse, Pending... rows) {
        return found(NOW, inUse, rows);
    }

    private static FactoryQueueView.Found found(Instant now, Map<UUID, Integer> inUse, Pending... rows) {
        return new FactoryQueueView.Found(new FactorySlots.Usage(true, 9, 0, inUse, now), List.of(rows));
    }

    /** The draft moves up one rank two seconds after the pass looked, and is then the older one of two equals. */
    @Test
    void aClaimRanksEveryRowWithItsOwnTime() {
        Pending draft = row(Kind.DRAFT, A, minutes(30).minusSeconds(1));
        Pending build = row(Kind.FIRST_BUILD, A, minutes(0));
        Instant claimed = NOW.plusSeconds(2);

        FactoryOrder deferred = new FactoryOrder(List.of(build), Map.of(), NOW);
        assertEquals(Optional.of(build), deferred.next());
        assertFalse(deferred.isStillFirst(build, found(claimed, Map.of(), draft, build)), "its read was deferred when the pass looked");

        FactoryOrder waiting = new FactoryOrder(List.of(draft, build), Map.of(), NOW);
        assertEquals(Optional.of(build), waiting.next());
        assertTrue(waiting.isStillFirst(build, later(Map.of(), draft, build)));
        assertFalse(waiting.isStillFirst(build, found(claimed, Map.of(), draft, build)));

        FactoryOrder alone = new FactoryOrder(List.of(draft), Map.of(), NOW);
        assertEquals(Optional.of(draft), alone.next());
        assertTrue(alone.isStillFirst(draft, found(claimed, Map.of(), draft, build)), "the picked row moves up too");
    }

    /** A build ended while the pass was sending, and its check was not there when the pass looked. */
    @Test
    void aRowThatCameLaterGoesFirstOnlyWhenItsPlaceIsAhead() {
        Pending skipped = row(Kind.FIRST_BUILD, A, minutes(9));
        Pending picked = row(Kind.FIRST_BUILD, A, minutes(8));
        FactoryOrder order = new FactoryOrder(List.of(skipped, picked), Map.of(), NOW);
        assertEquals(Optional.of(skipped), order.next());
        assertEquals(Optional.of(picked), order.next());

        assertTrue(order.isStillFirst(picked, later(Map.of(), skipped, picked)), "the row that could not be sent holds back nobody");
        assertTrue(order.isStillFirst(picked, later(Map.of(), picked, row(Kind.DRAFT, B, minutes(0)))));
        assertFalse(order.isStillFirst(picked, later(Map.of(), picked, row(Kind.CHECK, A, minutes(0)))));
    }

    /** A repository's own rows are sorted by rank first: its fresh check goes before its older draft. */
    @Test
    void theBestRowOfARepositoryStandsForIt() {
        Pending draft = row(Kind.DRAFT, A, minutes(20));
        Pending check = row(Kind.CHECK, A, minutes(1));
        Pending first = row(Kind.FIRST_BUILD, B, minutes(20));

        assertEquals(List.of(check, first, draft), order(Map.of(), draft, first, check));
    }

    /** Comparing every row with every other one takes minutes here. */
    @Test
    void aLargeBacklogIsOrderedInAMoment() {
        List<Pending> rows = new ArrayList<>();
        for (int n = 0; n < 40_000; n++) {
            rows.add(row(Kind.FIRST_BUILD, n % 2 == 0 ? A : B, minutes(n % 600)));
        }

        List<Pending> order = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> FactoryOrder.of(rows, Map.of(), NOW));

        assertEquals(rows.size(), order.size());
    }

    /** Comparing the first rows of every repository for each place takes minutes here. */
    @Test
    void aBacklogOfManyRepositoriesIsOrderedInAMoment() {
        List<Pending> rows = new ArrayList<>();
        for (int n = 0; n < 100_000; n++) {
            rows.add(row(Kind.FIRST_BUILD, new UUID(3, n), minutes(n % 600)));
        }

        List<Pending> order = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> FactoryOrder.of(rows, Map.of(), NOW));

        assertEquals(rows.size(), order.size());
    }

    /** The place of a repository among the others is worked out again for each of its rows. */
    @Test
    void aRepositoryMovesBackEachTimeItsRowTakesASlot() {
        UUID c = new UUID(0, 3);
        Pending a1 = row(Kind.FIRST_BUILD, A, minutes(9));
        Pending a2 = row(Kind.FIRST_BUILD, A, minutes(8));
        Pending b1 = row(Kind.FIRST_BUILD, B, minutes(7));
        Pending b2 = row(Kind.FIRST_BUILD, B, minutes(6));
        Pending b3 = row(Kind.FIRST_BUILD, B, minutes(5));
        Pending c1 = row(Kind.FIRST_BUILD, c, minutes(4));

        assertEquals(List.of(b1, a1, b2, a2, b3, c1), order(Map.of(A, 1, c, 3), a1, a2, b1, b2, b3, c1));
    }

    @Test
    void aRunWithoutARepositoryAndTheCallersCountsAreLeftAlone() {
        Map<UUID, Integer> inUse = new HashMap<>();
        inUse.put(null, 4);
        inUse.put(A, 1);
        Pending a = row(Kind.FIRST_BUILD, A, minutes(1));

        assertEquals(List.of(a), order(inUse, a));
        assertEquals(1, inUse.get(A));
    }
}
