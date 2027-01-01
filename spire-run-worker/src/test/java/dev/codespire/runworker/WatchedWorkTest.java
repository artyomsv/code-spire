package dev.codespire.runworker;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Work that hangs never holds the caller, and it is told to end. */
@Timeout(30)
class WatchedWorkTest {

    private static final Duration LONG = Duration.ofMinutes(5);

    private final CountDownLatch interrupted = new CountDownLatch(1);

    /** Waits as a read from a silent registry does. */
    private String hangs() throws InterruptedException {
        try {
            new CountDownLatch(1).await();
            return "TEST never";
        } catch (InterruptedException ended) {
            interrupted.countDown();
            throw ended;
        }
    }

    private NoCheckImages.Why endOf(Duration limit, BooleanSupplier isWanted) {
        return assertThrows(NoCheckImages.class, () -> WatchedWork.run(this::hangs, limit, isWanted)).why();
    }

    @Test
    void theAnswerAndTheFailureComeBack() throws ExecutionException {
        IllegalStateException failure = new IllegalStateException("TEST");

        assertEquals("TEST-answer", WatchedWork.run(() -> "TEST-answer", LONG, () -> true));
        assertSame(failure, assertThrows(ExecutionException.class, () -> WatchedWork.run(() -> {
            throw failure;
        }, LONG, () -> true)).getCause());
    }

    @Test
    void theLimitEndsTheWork() throws InterruptedException {
        assertEquals(NoCheckImages.Why.OUT_OF_TIME, endOf(Duration.ofMillis(50), () -> true));
        assertTrue(interrupted.await(10, TimeUnit.SECONDS));
    }

    @Test
    void workThatNobodyWantsIsEnded() throws InterruptedException {
        assertEquals(NoCheckImages.Why.NOT_WANTED, endOf(LONG, () -> false));
        assertTrue(interrupted.await(10, TimeUnit.SECONDS));
    }

    @Test
    void aShortFaultOfTheQuestionDoesNotThrowTheWorkAway() throws ExecutionException {
        CountDownLatch asked = new CountDownLatch(1);

        String answer = WatchedWork.run(() -> {
            asked.await();
            return "TEST-answer";
        }, LONG, () -> {
            asked.countDown();
            throw new IllegalStateException("TEST-no-database");
        });

        assertEquals("TEST-answer", answer);
    }

    @Test
    void onlyFailuresInARowEndTheQuestions() {
        AtomicBoolean fails = new AtomicBoolean(true);
        WatchedWork.PatientQuestion question = new WatchedWork.PatientQuestion(() -> {
            if (fails.get()) {
                throw new IllegalStateException("TEST-no-database");
            }
            return true;
        });

        for (int round = 0; round < 2; round++) {
            fails.set(true);
            for (int failed = 0; failed < WatchedWork.FAILED_QUESTIONS; failed++) {
                assertTrue(question.getAsBoolean());
            }
            fails.set(false);
            assertTrue(question.getAsBoolean(), "an answer begins the count again");
        }
        fails.set(true);
        for (int failed = 0; failed < WatchedWork.FAILED_QUESTIONS; failed++) {
            question.getAsBoolean();
        }
        assertThrows(IllegalStateException.class, question::getAsBoolean);
    }

    /** The stop of the worker interrupts the caller, and the handlers above it ask for that. */
    @Test
    void anInterruptOfTheCallerEndsTheWorkAndStays() throws InterruptedException {
        Thread.currentThread().interrupt();

        NoCheckImages.Why why = endOf(LONG, () -> true);

        assertTrue(Thread.interrupted(), "the flag is for the caller's own caller");
        assertEquals(NoCheckImages.Why.NOT_WANTED, why);
    }
}
