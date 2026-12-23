package dev.codespire.publisher;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Whatever the work for the store does, its caller goes on and one line says how it ended. */
class StoreWorkTest {

    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final OutcomeWriter outcome = new OutcomeWriter(new PrintStream(captured, true, StandardCharsets.UTF_8));

    /** A name lookup, or a disk that stopped: nothing there asks the budget. What it says later is not the caller's word. */
    @Test
    void workThatHangsIsLeftAndSaysNothingLater() {
        CountDownLatch never = new CountDownLatch(1);
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> new StoreWork(budget(Duration.ofMillis(50)))
                    .run(outcome, (limit, lines) -> {
                        lines.stored(1);
                        waitFor(never);
                    }));

            assertEquals("{\"event\":\"store_failed\",\"cause\":\"no_time\"}", output());
        } finally {
            never.countDown();
        }
    }

    @Test
    void workThatRunsOutOfMemoryCostsOnlyTheStore() {
        new StoreWork(budget(Duration.ofMinutes(1))).run(outcome, (limit, lines) -> {
            lines.stored(1);
            throw new OutOfMemoryError("TEST");
        });

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"other\"}", output());
    }

    /** What the JVM does in a container that is at its limit of processes: the error comes to the caller's own thread. */
    @Test
    void aThreadThatCannotStartCostsOnlyTheStore() {
        StoreWork work = new StoreWork(budget(Duration.ofMinutes(1)), task -> new Thread(task) {
            @Override
            public void start() {
                throw new OutOfMemoryError("TEST unable to create native thread");
            }
        });

        work.run(outcome, (limit, lines) -> lines.stored(1));

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"other\"}", output());
    }

    @Test
    void aThreadThatCannotBeMadeCostsOnlyTheStore() {
        new StoreWork(budget(Duration.ofMinutes(1)), task -> {
            throw new OutOfMemoryError("TEST");
        }).run(outcome, (limit, lines) -> lines.stored(1));

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"other\"}", output());
    }

    @Test
    void aThreadThatIsRefusedCostsOnlyTheStore() {
        new StoreWork(budget(Duration.ofMinutes(1)), task -> {
            throw new IllegalStateException("TEST");
        }).run(outcome, (limit, lines) -> lines.stored(1));

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"other\"}", output());
    }

    private static StoreBudget budget(Duration whole) {
        return StoreBudget.of(whole, System::nanoTime);
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String output() {
        return captured.toString(StandardCharsets.UTF_8).strip();
    }
}
