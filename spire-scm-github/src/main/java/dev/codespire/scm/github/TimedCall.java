package dev.codespire.scm.github;

import java.io.UncheckedIOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * One GitHub call with a limit on the whole of it: every redirect and the reading of the body. The limit of a request
 * holds for one hop and only until its headers arrive, so on its own it does not end a slow call
 * (artyomsv/code-spire#727).
 */
final class TimedCall {

    private TimedCall() {
    }

    /**
     * Runs {@code call} on its own thread, which is interrupted at the limit; that cancels its request.
     *
     * @param what the method and path, for the failure's message
     * @throws UncheckedIOException when the call did not end in time; what GitHub did with it is unknown
     */
    static <T> T within(Duration limit, String what, Supplier<T> call) {
        FutureTask<T> task = new FutureTask<>(call::get);
        Thread.ofVirtual().start(task);
        try {
            return task.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            throw new UncheckedIOException(new HttpTimeoutException("GitHub API " + what + " did not end in its time limit"));
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted calling GitHub API", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw new IllegalStateException("GitHub API " + what + " failed", e.getCause());
        }
    }
}
