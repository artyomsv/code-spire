package dev.codespire.scm.github;

import dev.codespire.contract.scm.LogTail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The end of a response body that may be very large, read as a stream, and the size of the whole. */
final class BodyTail {

    /** The most a tail read takes from the network, so a huge log cannot hold a diff-fetch. */
    static final long MAX_READ_BYTES = 16L * 1024 * 1024;

    /** The longest a tail read may take, redirects and body together. */
    static final Duration DEADLINE = Duration.ofSeconds(30);

    /** @param endNanos the {@link System#nanoTime()} by which the body must be read; {@code path} names it in an error */
    record Ask(int maxBytes, long endNanos, String path) {
    }

    private BodyTail() {
    }

    static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // The answer is already decided by its status; a failed close changes nothing.
        }
    }

    /** The size is counted at the body's end; past the read cap it is what the host declared, or unknown. */
    static LogTail read(HttpResponse<InputStream> response, Ask ask) {
        LogTail tail = within(response.body(), ask);
        OptionalLong declared = response.headers().firstValueAsLong("Content-Length");
        return tail.totalBytes() != null || declared.isEmpty() ? tail
                : new LogTail(tail.text(), tail.reachedEnd(), declared.getAsLong());
    }

    /**
     * Read on its own thread so the deadline holds while a read blocks: a request timeout bounds only the wait for the
     * headers, and a host that sends them and then stalls would hold the diff-fetch for good (review of PR #493). At the
     * deadline the stream is closed, which ends the blocked read.
     */
    private static LogTail within(InputStream body, Ask ask) {
        CompletableFuture<LogTail> read = new CompletableFuture<>();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream in = body) {
                read.complete(of(in, ask.maxBytes(), MAX_READ_BYTES));
            } catch (IOException | RuntimeException e) {
                read.completeExceptionally(e);
            }
        });
        try {
            return read.get(Math.max(0, ask.endNanos() - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            closeQuietly(body);
            reader.interrupt();
            throw new GitHubApiException(408, "GET", ask.path(), "the body was not read within its deadline");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closeQuietly(body);
            throw new IllegalStateException("Interrupted reading GitHub API GET " + ask.path(), e);
        } catch (ExecutionException e) {
            throw new UncheckedIOException("GitHub API GET " + ask.path() + " I/O failure",
                    e.getCause() instanceof IOException io ? io : new IOException(e.getCause()));
        }
    }

    /** The last {@code maxBytes} of the first {@code maxRead} bytes of a stream, and whether that was its end. */
    static LogTail of(InputStream in, int maxBytes, long maxRead) throws IOException {
        byte[] ring = new byte[Math.max(1, maxBytes)];
        byte[] chunk = new byte[8192];
        long total = 0;
        int n = 0;
        while (total < maxRead && (n = in.read(chunk, 0, (int) Math.min(chunk.length, maxRead - total))) != -1) {
            for (int i = 0; i < n; i++) {
                ring[(int) ((total + i) % ring.length)] = chunk[i];
            }
            total += n;
        }
        // Exactly at the cap: one more byte says whether the body went on.
        boolean ended = n == -1 || in.read() == -1;
        return new LogTail(text(ring, total), ended, ended ? total : null);
    }

    /** The ring's bytes in order, as UTF-8, without the rest of a character the cut split. */
    private static String text(byte[] ring, long total) {
        int kept = (int) Math.min(total, ring.length);
        byte[] out = new byte[kept];
        int start = (int) ((total - kept) % ring.length);
        for (int i = 0; i < kept; i++) {
            out[i] = ring[(start + i) % ring.length];
        }
        int skip = 0;
        while (total > kept && skip < out.length && (out[skip] & 0xC0) == 0x80) {
            skip++;
        }
        return new String(out, skip, out.length - skip, StandardCharsets.UTF_8);
    }
}
