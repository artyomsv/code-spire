package dev.codespire.publisher;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/** Work for the build store, on a thread of its own, beside a caller whose own result must not be lost. */
final class StoreWork {

    /** What is done, which writes its lines to {@code lines}. */
    @FunctionalInterface
    interface Task {
        void run(StoreBudget limit, OutcomeWriter lines);
    }

    /** The work asks its budget itself. This is for work that hangs where it cannot ask, and it is inside the arm's reserve. */
    private static final Duration GRACE = Duration.ofSeconds(5);

    private final StoreBudget limit;

    private final ThreadFactory threads;

    StoreWork(StoreBudget limit) {
        this(limit, Thread.ofPlatform().daemon().name("build-store").uncaughtExceptionHandler((thread, thrown) -> { })
                .factory());
    }

    StoreWork(StoreBudget limit, ThreadFactory threads) {
        this.limit = limit;
        this.threads = threads;
    }

    /**
     * The lines are written only once the work has ended, so work that was left cannot write beside the caller's last line.
     * Whatever it throws, an {@link OutOfMemoryError} too, ends its thread alone; its text is not printed, because it may
     * hold the link. Never throws, also when there is no thread: a container at its limit of processes gets that error here.
     */
    void run(OutcomeWriter outcome, Task task) {
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        OutcomeWriter lines = outcome.to(new PrintStream(written, true, StandardCharsets.UTF_8));
        AtomicBoolean isDone = new AtomicBoolean();
        try {
            Duration left = limit.left();
            Thread worker = threads.newThread(() -> {
                task.run(limit, lines);
                isDone.set(true);
            });
            worker.start();
            if (!worker.join(left.plus(GRACE))) {
                outcome.storeFailed(StoreUnavailableException.NO_TIME);
            } else if (isDone.get()) {
                outcome.copy(written.toString(StandardCharsets.UTF_8));
            } else {
                outcome.storeFailed(StoreUnavailableException.OTHER);
            }
        } catch (StoreUnavailableException noTime) {
            outcome.storeFailed(noTime.why());
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            outcome.storeFailed(StoreUnavailableException.OTHER);
        } catch (OutOfMemoryError | RuntimeException noThread) {
            outcome.storeFailed(StoreUnavailableException.OTHER);
        }
    }
}
