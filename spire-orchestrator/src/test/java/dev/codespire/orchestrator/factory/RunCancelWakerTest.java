package dev.codespire.orchestrator.factory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RunCancelWakerTest {

    private final RunCancelWaker waker = new RunCancelWaker();

    private final Semaphore begun = new Semaphore(0);

    private final Semaphore mayEnd = new Semaphore(0);

    private void sweep() {
        begun.release();
        mayEnd.acquireUninterruptibly();
    }

    private boolean isBegun() throws InterruptedException {
        return begun.tryAcquire(10, TimeUnit.SECONDS);
    }

    /** What became due after that sweep had read its rows needs one more, and a hundred of them need only one. */
    @Test
    void whoeverAsksDuringASweepGetsOneMore() throws Exception {
        waker.soon(this::sweep);
        assertTrue(isBegun());

        for (int start = 0; start < 100; start++) {
            waker.soon(this::sweep);
        }
        assertEquals(0, begun.availablePermits(), "two at a time");
        mayEnd.release();
        assertTrue(isBegun(), "nobody sends what became due meanwhile");

        mayEnd.release();
        assertFalse(begun.tryAcquire(200, TimeUnit.MILLISECONDS), "one sweep for each start");
    }

    @Test
    void aSweepThatFailedIsNotTheLast() throws Exception {
        waker.soon(() -> {
            begun.release();
            throw new IllegalStateException("TEST database away");
        });
        assertTrue(isBegun());

        mayEnd.release();
        waker.soon(this::sweep);

        assertTrue(isBegun());
    }
}
