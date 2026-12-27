package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.ShutdownEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkInHandTest {

    private static final int THREADS = 8;

    private static final int ROUNDS = 200;

    private final WorkInHand hand = new WorkInHand();

    @Test
    void workThatWasEnteredIsInHandUntilItIsLeft() {
        assertTrue(hand.isEmpty());

        assertTrue(hand.enter("TEST-run"));
        assertEquals(List.of("TEST-run"), hand.names());

        hand.leave("TEST-run");
        assertTrue(hand.isEmpty());
    }

    @Test
    void aDrainRefusesNewWorkAndKeepsWhatIsInHand() {
        hand.enter("TEST-run");
        assertFalse(hand.isDraining());

        hand.drain();

        assertTrue(hand.isDraining());
        assertFalse(hand.enter("TEST-next"));
        assertEquals(List.of("TEST-run"), hand.names());
    }

    /** The broker may deliver one command twice at once. */
    @Test
    void twoEntriesOfOneNameNeedTwoLeaves() {
        hand.enter("TEST-run");
        hand.enter("TEST-run");

        hand.leave("TEST-run");
        assertFalse(hand.isEmpty());

        hand.leave("TEST-run");
        assertTrue(hand.isEmpty());
    }

    @Test
    void aPublicationIsTakenAndCountedInADrain() {
        hand.drain();
        List<List<String>> seen = new ArrayList<>();

        hand.during("TEST-run", () -> seen.add(hand.names()));

        assertEquals(List.of(List.of("TEST-run")), seen);
        assertTrue(hand.isEmpty());
    }

    @Test
    void aPublicationThatFailsIsLeft() {
        assertThrows(IllegalStateException.class, () -> hand.during("TEST-run", () -> {
            throw new IllegalStateException("TEST broker away");
        }));

        assertTrue(hand.isEmpty());
    }

    /** The stop follows that answer and would cut it. */
    @Test
    void nothingIsTakenOnceSomebodyWasToldThatNothingIsLeft() {
        hand.drain();
        List<String> done = new ArrayList<>();
        assertTrue(hand.whenEmpty(() -> false));
        assertTrue(hand.during("TEST-run", () -> done.add("told nobody")), "nobody stops this worker");

        assertTrue(hand.whenEmpty(() -> true));
        assertFalse(hand.during("TEST-run", () -> done.add("too late")));
        assertTrue(hand.whenEmpty(() -> false));
        assertFalse(hand.during("TEST-run", () -> done.add("much too late")), "it cannot be taken back");

        assertEquals(List.of("told nobody"), done);
        assertTrue(hand.isEmpty());
    }

    @Test
    void anAnswerForAnEmptyHandIsGivenOnlyThen() {
        List<String> given = new ArrayList<>();
        hand.enter("TEST-run");
        assertFalse(hand.whenEmpty(() -> given.add("too early")));

        hand.leave("TEST-run");
        assertTrue(hand.whenEmpty(() -> given.add("in time")));

        assertEquals(List.of("in time"), given);
    }

    /** A drain that saw nothing in hand must not find something there later. */
    @Test
    void nothingIsEnteredOnceADrainSawTheHandEmpty() throws InterruptedException {
        for (int round = 0; round < ROUNDS; round++) {
            WorkInHand one = new WorkInHand();
            AtomicInteger entered = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                threads.add(Thread.ofVirtual().start(() -> {
                    awaitUninterrupted(start);
                    if (one.enter("TEST-run")) {
                        entered.incrementAndGet();
                    }
                }));
            }
            start.countDown();
            one.drain();
            boolean sawNothing = one.isEmpty();
            for (Thread thread : threads) {
                thread.join();
            }

            assertEquals(sawNothing, one.isEmpty(), "work was entered after the drain had begun");
            assertEquals(entered.get() == 0, one.isEmpty(), "work passed the flag and was not counted");
        }
    }

    private static void awaitUninterrupted(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aStopNamesWhatIsLeft() {
        hand.enter("TEST-run");
        hand.enter("sign-in TEST-sign-in");

        String logged = LoggedText.of(WorkInHand.class, () -> hand.logLeft(null));

        assertTrue(logged.contains("TEST-run") && logged.contains("sign-in TEST-sign-in"), logged);
    }

    /** An ended run is no longer in hand, so a later log would name nothing. */
    @Test
    void theStopIsObservedBeforeTheRunsEnd() throws NoSuchMethodException {
        Parameter event = WorkInHand.class.getDeclaredMethod("logLeft", ShutdownEvent.class).getParameters()[0];

        assertTrue(event.isAnnotationPresent(Observes.class), "nothing calls it");
        assertEquals(RunWorkerStatusReporter.BEFORE_THE_RUNS_END, event.getAnnotation(Priority.class).value());
    }

    @Test
    void aStopWithNothingInHandSaysNothing() {
        assertEquals("", LoggedText.of(WorkInHand.class, () -> hand.logLeft(null)));
    }
}
