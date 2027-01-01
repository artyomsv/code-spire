package dev.codespire.scm.github;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The fixed body deadline and safe byte counters shared by both job log readers. */
final class BodyDeadline {
    private static final System.Logger LOG = System.getLogger(BodyTail.class.getName());
    volatile long consumed;
    private volatile boolean stopped;

    boolean stopped() {
        return stopped || Thread.currentThread().isInterrupted();
    }

    static OptionalLong declaredLength(HttpResponse<?> response) {
        if (response.headers().firstValue("Transfer-Encoding").isPresent()) return OptionalLong.empty();
        List<String> values = response.headers().allValues("Content-Length");
        if (values.size() != 1 || !values.getFirst().matches("[0-9]+")) return OptionalLong.empty();
        try {
            return OptionalLong.of(Long.parseLong(values.getFirst()));
        } catch (NumberFormatException invalid) {
            return OptionalLong.empty();
        }
    }

    /** The request timeout ends at headers. A separate reader lets the caller interrupt even a blocked read. */
    <T> T within(HttpResponse<InputStream> response, BodyTail.Ask ask, Callable<T> task) throws BodyTail.Expired {
        InputStream body = response.body();
        FutureTask<T> read = new FutureTask<>(task);
        boolean timedOut = false;
        try {
            return await(read, ask);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted reading GitHub API GET " + ask.path(), interrupted);
        } catch (BodyTail.Expired expired) {
            timedOut = true;
            throw expired;
        } finally {
            stopped = true;
            read.cancel(true);
            BodyTail.closeQuietly(body);
            if (timedOut) warn(response, ask.jobId());
        }
    }

    private <T> T await(FutureTask<T> read, BodyTail.Ask ask) throws BodyTail.Expired, InterruptedException {
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (ask.endNanos() - System.nanoTime() <= 0) throw new TimeoutException();
            Thread.ofVirtual().start(read);
            T result = read.get(ask.endNanos() - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (ask.endNanos() - System.nanoTime() <= 0) throw new TimeoutException();
            return result;
        } catch (TimeoutException e) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            throw new BodyTail.Expired();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            if (e.getCause() instanceof Error error) throw error;
            throw new UncheckedIOException("GitHub API GET " + ask.path() + " I/O failure",
                    e.getCause() instanceof IOException io ? io : new IOException(e.getCause()));
        }
    }

    private void warn(HttpResponse<?> response, String jobId) {
        OptionalLong length = declaredLength(response);
        LOG.log(System.Logger.Level.WARNING,
                "GitHub job log body deadline expired: job={0} version={1} status={2} bytes={3} Content-Length={4}",
                jobId, response.version(), Integer.toString(response.statusCode()), Long.toString(consumed),
                length.isPresent() ? Long.toString(length.getAsLong()) : "unknown");
    }
}
