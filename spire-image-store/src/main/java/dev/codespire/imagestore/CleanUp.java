package dev.codespire.imagestore;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Removes what a test of a registry wrote, on a thread of its own. The test has its result by then, and no deletion can
 * change it. Only {@link #close()} waits for a slow one, and not for long. What stays is an image of a few
 * bytes with a tag of its own.
 */
final class CleanUp implements AutoCloseable {

    /** For all deletions of one test, and for the wait in {@link #close()}. */
    static final Duration BUDGET = Duration.ofSeconds(3);

    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("registry-clean-up").factory());

    /** @param paths in the order of their removal. It never throws */
    void start(RegistryRepository repository, List<String> paths) {
        if (paths.isEmpty()) {
            return;
        }
        try {
            worker.execute(() -> remove(repository, paths));
        } catch (RejectedExecutionException closed) {
            // The caller ended the test itself and does not wait for more.
        }
    }

    private static void remove(RegistryRepository repository, List<String> paths) {
        long end = System.nanoTime() + BUDGET.toNanos();
        for (String path : paths) {
            Duration left = Duration.ofNanos(end - System.nanoTime());
            if (!left.isPositive()) {
                return;
            }
            try {
                repository.delete(path, left);
            } catch (RuntimeException failed) {
                // Whatever it is, the test has its result. The next path can still work, but each one would try a refused
                // login again.
                if (isRefusedLogin(failed) && paths.isEmpty()) {
                    return;
                }
            }
        }
    }

    private static boolean isRefusedLogin(RuntimeException failed) {
        return failed instanceof ImageStoreException refused && refused.fault() == ImageStoreFault.REFUSED_LOGIN;
    }

    /** Lets a removal that has begun come to its end, within the budget. */
    @Override
    public void close() {
        worker.shutdown();
        try {
            worker.awaitTermination(BUDGET.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
        }
        worker.shutdownNow();
    }
}
