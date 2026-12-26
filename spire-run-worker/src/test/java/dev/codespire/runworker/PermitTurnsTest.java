package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
        waitsForMoreThan(0); // Its time runs from its arrival, which is over now.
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

        permitted.get(10, TimeUnit.SECONDS); // Without the stop it would wait for half a minute.
        assertGivenBackAfterAFault();
    }

    /** At half of the life for the publication, and at the end for the way back. */
    @Test
    void theWaitForATurnEndsWithThePermit() {
        permit = endingIn(Duration.ofSeconds(4));

        String logged = LoggedText.of(WorkRunWorker.class, () -> isDone(theWaitingPermit()));

        assertEquals(0, asked.get());
        assertEquals(2, logged.split("it goes back unused", -1).length, "once: " + logged);
        assertEquals(2, logged.split("it could not go back", -1).length, "once: " + logged);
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

    /** A permit of a minute, and this worker has 8 seconds for it. */
    @Test
    void aPermitWhoseTurnCameTooLateGoesBack() {
        fixture.builds.handBacks.limit = Duration.ofSeconds(8);

        String logged = LoggedText.of(WorkRunWorker.class, () -> {
            Future<?> permitted = theWaitingPermit();
            sleeps(4_000);
            othersEnd();
            isDone(permitted);
        });

        assertTrue(logged.contains("waited too long for the permits before it"), logged);
        assertGivenBackAfterAFault();
    }

    private static void sleeps(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException stopped) {
            throw new AssertionError(stopped);
        }
    }

    /** That can take minutes, and it uses no connection. */
    @Test
    void aPermitHasNoTurnWhileItsClaimWaitsForACheck() {
        List<Boolean> free = new CopyOnWriteArrayList<>();
        Runnable look = () -> {
            free.add(othersTakeAllTurns());
            othersEnd();
        };
        theFirstClaimFindsACheck(look);

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(true, false), free, "during the wait, and in the claim after it");
        assertEquals(List.of(leases.ownerId()), owners);
    }

    private void theFirstClaimFindsACheck(Runnable look) {
        fixture.builds.publications = new WorkPublicationClaims() {
            private boolean isBusy = true;

            @Override
            HeldClaim attempt(RunCommand.PublishWorkRun request, WaitLimit wait) {
                if (isBusy) {
                    isBusy = false;
                    return HeldClaim.busy(List.of());
                }
                look.run();
                return publications.attempt(request, wait);
            }
        };
        fixture.builds.publications.users = new HeldBuildUsers() {
            @Override
            boolean end(String heldRunId, List<UUID> attempts, Duration limit) {
                look.run();
                return true;
            }
        };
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

    private void waitsForMoreThan(int before) {
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            while (fixture.builds.handBacks.turns.waitingNow() <= before) {
                sleeps(10);
            }
        });
    }

    @Test
    void turnsAreGivenInTheOrderOfArrival() throws Exception {
        PermitTurns turns = fixture.builds.handBacks.turns;
        assertTrue(othersTakeAllTurns());
        List<String> order = new CopyOnWriteArrayList<>();
        List<Future<?>> waiting = new ArrayList<>();
        for (String name : List.of("TEST-first", "TEST-second", "TEST-third")) {
            int before = turns.waitingNow();
            waiting.add(threads.submit(() -> {
                if (turns.take(name, () -> true)) {
                    order.add(name);
                    turns.end(name);
                }
                return null;
            }));
            waitsForMoreThan(before);
        }

        turns.end(others.getFirst());

        for (Future<?> one : waiting) {
            one.get(30, TimeUnit.SECONDS);
        }
        assertEquals(List.of("TEST-first", "TEST-second", "TEST-third"), order);
    }
}
