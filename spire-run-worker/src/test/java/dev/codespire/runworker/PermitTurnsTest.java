package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Only so many permits ask the arm and the database at once (artyomsv/code-spire#679). The others wait, and are in hand. */
@QuarkusTest
class PermitTurnsTest extends PermitCase {

    private final List<Object> others = new ArrayList<>();

    private final AtomicInteger asked = new AtomicInteger();

    /** @return false when some turn was not free */
    private boolean othersTakeAllTurns() {
        boolean isEachFree = true;
        for (int i = 0; i < PermitTurns.AT_ONCE; i++) {
            Object other = new Object();
            others.add(other);
            isEachFree &= fixture.builds.handBacks.turns.isTakenAtOnce(other);
        }
        return isEachFree;
    }

    private void othersEnd() {
        others.forEach(fixture.builds.handBacks.turns::end);
        others.clear();
    }

    /** With every turn taken. */
    private Future<?> theWaitingPermit() {
        assertTrue(othersTakeAllTurns(), "the case this test is for");
        fixture.runtime.duringTheList = asked::incrementAndGet;
        Future<?> permitted = threads.submit(() -> controlOf(fixture).onControl(permit));
        assertThrows(TimeoutException.class, () -> permitted.get(500, TimeUnit.MILLISECONDS));
        assertEquals(0, asked.get(), "it asked the arm without a turn");
        return permitted;
    }

    @Test
    void aPermitWaitsInHandForItsTurn() throws Exception {
        Future<?> permitted = theWaitingPermit();
        assertEquals(List.of(held.runId()), fixture.builds.hand.names(), "a drain would end");

        fixture.builds.handBacks.turns.end(others.getFirst());

        permitted.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** The stop has no time to wait for the others. */
    @Test
    void aStopGivesAPermitBackThatWaitsForItsTurn() throws Exception {
        Future<?> permitted = theWaitingPermit();

        stops();

        permitted.get(30, TimeUnit.SECONDS);
        assertGivenBack();
    }

    @Test
    void theWaitForATurnEndsWithThePermit() throws Exception {
        permit = endingIn(Duration.ofSeconds(2));

        String logged = LoggedText.of(WorkRunWorker.class, () -> isDone(theWaitingPermit()));

        assertEquals(0, asked.get());
        assertEquals(2, logged.split("ended while it waited", -1).length, "once: " + logged);
        assertEquals("ready", rowOf(held).state());
        assertTrue(fixture.builds.hand.isEmpty());
    }

    private static void isDone(Future<?> permitted) {
        try {
            permitted.get(30, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    /** A publisher that starts now would not be done before the permit ends. */
    @Test
    void aPermitWhoseTurnCameTooLateGoesBack() throws Exception {
        permit = endingIn(Duration.ofSeconds(8));
        Future<?> permitted = theWaitingPermit();
        TimeUnit.MILLISECONDS.sleep(4_000);

        othersEnd();

        permitted.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(), owners);
        assertTrue(declined.isDeclined(permit));
    }

    /** Or a few permits that find no arm would keep all others out. */
    @Test
    void aPermitHasNoTurnWhileItOnlyWaits() {
        List<Boolean> free = new CopyOnWriteArrayList<>();
        fixture.builds.handBacks.pause = wait -> {
            free.add(othersTakeAllTurns());
            othersEnd();
        };
        theFirstListFails();
        isDrained();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(true, true), free, "between two tries, and for a living worker");
        assertGivenBackAfterAFault();
    }

    /** A publisher works for minutes. */
    @Test
    void aPermitHasNoTurnWhileItsPublisherWorks() {
        List<Boolean> free = new CopyOnWriteArrayList<>();
        fixture.runtime.duringPublication = () -> {
            free.add(othersTakeAllTurns());
            othersEnd();
        };

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(true), free);
        assertTrue(fixture.builds.hand.isEmpty());
        assertFalse(fixture.builds.active.contains(held.runId()));
    }

    @Test
    void turnsAreGivenInTheOrderOfArrival() throws Exception {
        PermitTurns turns = fixture.builds.handBacks.turns;
        assertTrue(othersTakeAllTurns());
        List<String> order = new CopyOnWriteArrayList<>();
        List<Future<?>> waiting = new ArrayList<>();
        for (String name : List.of("TEST-first", "TEST-second", "TEST-third")) {
            waiting.add(threads.submit(() -> {
                if (turns.take(name, () -> true)) {
                    order.add(name);
                    turns.end(name);
                }
                return null;
            }));
            TimeUnit.MILLISECONDS.sleep(100);
        }

        turns.end(others.getFirst());

        for (Future<?> one : waiting) {
            one.get(30, TimeUnit.SECONDS);
        }
        assertEquals(List.of("TEST-first", "TEST-second", "TEST-third"), order);
    }
}
