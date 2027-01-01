package dev.codespire.orchestrator.imageregistry;

import dev.codespire.imagestore.ImageStoreException;
import dev.codespire.imagestore.ImageStoreFault;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The end of a registry test. */
class ImageRegistryTimeLimitTest {

    private static final Duration PLENTY = Duration.ofSeconds(20);

    private final AtomicInteger stops = new AtomicInteger();

    @Test
    void aTestThatTakesTooLongIsStopped() throws InterruptedException {
        CountDownLatch stopped = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        Runnable silent = () -> {
            awaitWhateverHappens(stopped);
            ended.countDown();
        };

        assertEquals(Optional.of(ImageStoreFault.TIMED_OUT),
                ImageRegistryTestCall.within(Duration.ofSeconds(1), silent, stopped::countDown));

        assertTrue(ended.await(PLENTY.toSeconds(), TimeUnit.SECONDS), "the test still runs");
    }

    @Test
    void aTestThatEndsGivesItsFaultAndIsClosed() {
        assertEquals(Optional.empty(), ImageRegistryTestCall.within(PLENTY, () -> { }, stops::incrementAndGet));
        assertEquals(Optional.of(ImageStoreFault.REFUSED_WRITE), ImageRegistryTestCall.within(PLENTY, () -> {
            throw new ImageStoreException(ImageStoreFault.REFUSED_WRITE);
        }, stops::incrementAndGet));
        assertEquals(2, stops.get());
    }

    /** The close of the image store waits for a clean-up, for 3 seconds at most. */
    @Test
    void aSlowCleanUpDoesNotChangeTheResult() {
        Duration limit = Duration.ofSeconds(1);

        assertEquals(Optional.empty(), ImageRegistryTestCall.within(limit, () -> { }, () -> {
            LockSupport.parkNanos(limit.plusMillis(500).toNanos());
            stops.incrementAndGet();
        }));

        assertEquals(1, stops.get());
    }

    @Test
    void anUnknownFailureLosesItsText() {
        IllegalStateException broken = assertThrows(IllegalStateException.class,
                () -> ImageRegistryTestCall.within(PLENTY, () -> {
                    throw new IllegalArgumentException("https://registry.invalid");
                }, stops::incrementAndGet));

        for (Throwable each = broken; each != null; each = each.getCause()) {
            assertFalse(each.toString().contains("registry.invalid"), each.toString());
        }
        assertEquals(1, stops.get());
    }

    /** A read from a socket does not end at an interrupt, and neither does this. */
    private static void awaitWhateverHappens(CountDownLatch latch) {
        while (true) {
            try {
                latch.await();
                return;
            } catch (InterruptedException ignored) {
                // Goes on, as a socket does.
            }
        }
    }
}
