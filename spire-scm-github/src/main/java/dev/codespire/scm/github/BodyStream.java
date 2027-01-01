package dev.codespire.scm.github;

import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Attempt;
import dev.codespire.contract.scm.CheckLogStream.Result;
import dev.codespire.contract.scm.CheckLogStream.Stop;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.http.HttpResponse;
import java.util.OptionalLong;

/** One response, with a single borrowed buffer and no retained raw bytes. */
final class BodyStream<T> {
    private final BodyDeadline clock = new BodyDeadline();
    private final Attempt<T> consumer;
    private int delivered;

    BodyStream(Attempt<T> consumer) {
        this.consumer = consumer;
    }

    int delivered() {
        return delivered;
    }

    Result<T> read(HttpResponse<InputStream> response, BodyTail.Ask ask) {
        OptionalLong length = BodyDeadline.declaredLength(response);
        Stop stop;
        try {
            stop = clock.within(response, ask, () -> consume(response.body(), ask.maxBytes(), length));
        } catch (BodyTail.Expired expired) {
            stop = Stop.TIME;
        }
        return finish(stop, length);
    }

    private Stop consume(InputStream body, int budget, OptionalLong length) throws IOException {
        int limit = (int) Math.min(budget, BodyTail.MAX_READ_BYTES);
        byte[] chunk = new byte[CheckLogStream.CHUNK_BYTES];
        while (delivered < limit) {
            if (clock.stopped()) throw new InterruptedIOException();
            int count = body.read(chunk, 0, Math.min(chunk.length, limit - delivered));
            if (count < 0) return Stop.EOF;
            clock.consumed += count;
            deliver(chunk, count);
        }
        if (length.isPresent()) return length.getAsLong() == delivered ? Stop.EOF : Stop.SIZE;
        if (clock.stopped()) throw new InterruptedIOException();
        if (body.read() < 0) return Stop.EOF;
        clock.consumed++;
        return Stop.SIZE;
    }

    // Cancellation can race the return of a blocking read. Never publish into a finalized attempt.
    private synchronized void deliver(byte[] chunk, int count) throws InterruptedIOException {
        if (clock.stopped()) throw new InterruptedIOException();
        consumer.accept(chunk, count);
        delivered += count;
    }

    private synchronized Result<T> finish(Stop stop, OptionalLong length) {
        OptionalLong total = stop == Stop.EOF ? OptionalLong.of(delivered) : length;
        T value = consumer.finish(stop);
        return new Result<>(stop, total, stop == Stop.TIME && delivered == 0 ? null : value);
    }
}
