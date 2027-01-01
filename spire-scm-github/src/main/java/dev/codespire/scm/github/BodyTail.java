package dev.codespire.scm.github;

import dev.codespire.contract.scm.LogTail;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.OptionalLong;

/** The end of a response body that may be very large, read as a stream, and the size of the whole. */
final class BodyTail {

    /** The most a tail read takes from the network, so a huge log cannot hold a diff-fetch. */
    static final long MAX_READ_BYTES = 16L * 1024 * 1024;

    /** The longest a tail read may take, redirects and body together. */
    static final Duration DEADLINE = Duration.ofSeconds(30);

    /** @param endNanos the {@link System#nanoTime()} by which the body must be read; {@code path} names it in an error */
    record Ask(int maxBytes, long endNanos, String path, String jobId) {
    }

    static final Duration BODY_LIMIT = Duration.ofSeconds(5);

    /** A local expiry is distinct from a server returning HTTP 408. */
    static final class Expired extends Exception {}

    private final BodyDeadline progress = new BodyDeadline();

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
    static LogTail read(HttpResponse<InputStream> response, Ask ask) throws Expired {
        BodyTail reader = new BodyTail();
        LogTail tail = reader.progress.within(response, ask,
                () -> reader.consume(response.body(), ask.maxBytes(), MAX_READ_BYTES));
        OptionalLong declared = BodyDeadline.declaredLength(response);
        return tail.totalBytes() != null || declared.isEmpty() ? tail
                : new LogTail(tail.text(), tail.reachedEnd(), declared.getAsLong());
    }

    /** The last {@code maxBytes} of the first {@code maxRead} bytes of a stream, and whether that was its end. */
    static LogTail of(InputStream in, int maxBytes, long maxRead) throws IOException {
        return new BodyTail().consume(in, maxBytes, maxRead);
    }

    private LogTail consume(InputStream in, int maxBytes, long maxRead) throws IOException {
        byte[] ring = new byte[Math.max(1, maxBytes)];
        byte[] chunk = new byte[8192];
        long total = 0;
        int n = 0;
        while (total < maxRead && (n = in.read(chunk, 0, (int) Math.min(chunk.length, maxRead - total))) != -1) {
            progress.consumed = total + n;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            for (int i = 0; i < n; i++) {
                ring[(int) ((total + i) % ring.length)] = chunk[i];
            }
            total += n;
        }
        // Exactly at the cap: one more byte says whether the body went on.
        boolean ended = n == -1 || in.read() == -1;
        if (!ended) progress.consumed++;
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
