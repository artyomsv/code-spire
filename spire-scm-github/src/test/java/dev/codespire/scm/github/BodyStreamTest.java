package dev.codespire.scm.github;

import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Result;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Timeout(15)
class BodyStreamTest {
    private static final Duration LIMIT = Duration.ofSeconds(8);

    @ParameterizedTest
    @CsvSource({"0, 1", "37, 100", "8193, 8193", "8194, 8193", "8388608, 8388608", "1000000000, 20000000"})
    void boundsGeneratedBodiesWithAndWithoutLength(int size, int budget) {
        check(new Generated(size), budget, OptionalLong.of(size));
        check(new Generated(size), budget, OptionalLong.empty());
    }

    private static void check(Generated body, int budget, OptionalLong declared) {
        Ordered consumer = new Ordered();
        int expected = Math.min(body.size, Math.min(budget, 16 * 1024 * 1024));
        Stop stop = expected == body.size ? Stop.EOF : Stop.SIZE;
        Result<Integer> result = new BodyStream<>(consumer).read(response(body, declared), ask(budget, LIMIT));
        OptionalLong total = stop == Stop.EOF ? OptionalLong.of(body.size) : declared;
        assertEquals(new Result<>(stop, total, expected), result);
        assertEquals(expected + (stop == Stop.SIZE && declared.isEmpty() ? 1 : 0), body.position);
        assertEquals(declared.isEmpty() && expected == Math.min(budget, BodyTail.MAX_READ_BYTES) ? 1 : 0, body.probes);
        assertTrue(body.closed);
    }

    @Test
    void chunkedFramingOverridesAnUntrustedLengthAtTheBoundary() {
        Generated body = new Generated(11);
        HttpResponse<InputStream> response = response(body, OptionalLong.empty());
        Map<String, List<String>> headers = Map.of("Content-Length", List.of("10"),
                "Transfer-Encoding", List.of("chunked"));
        when(response.headers()).thenReturn(HttpHeaders.of(headers, (name, value) -> true));
        Result<Integer> result = new BodyStream<>(new Ordered()).read(response, ask(10, LIMIT));
        assertEquals(new Result<>(Stop.SIZE, OptionalLong.empty(), 10), result);
        assertEquals(1, body.probes);
        assertTrue(body.closed);
    }

    @Test
    void consumerFailureClosesWithoutDraining() {
        Generated body = new Generated(1000000);
        Ordered failing = new Ordered() {
            @Override public void accept(byte[] buffer, int length) {
                throw new IllegalArgumentException();
            }
        };
        assertThrows(IllegalArgumentException.class, () -> new BodyStream<>(failing)
                .read(response(body, OptionalLong.empty()), ask(body.size, LIMIT)));
        assertTrue(body.closed);
        assertTrue(body.position <= CheckLogStream.CHUNK_BYTES);
    }

    @Test
    void timeoutBeforeDeliveryHasNoConsumerValue() {
        Generated body = new Generated(10);
        Result<Integer> result = new BodyStream<>(new Ordered()).read(response(body, OptionalLong.of(10)),
                ask(10, Duration.ZERO));
        assertEquals(new Result<>(Stop.TIME, OptionalLong.of(10), null), result);
        assertTrue(body.closed);
    }

    @Test
    void stalledProbeIsCancelledAndNeverDelivered() throws Exception {
        Blocked body = new Blocked();
        Result<Integer> result = new BodyStream<>(new Ordered()).read(response(body, OptionalLong.empty()),
                ask(10, Duration.ofMillis(500)));
        assertEquals(new Result<>(Stop.TIME, OptionalLong.empty(), 10), result);
        body.assertStopped();
    }

    @Test
    void interruptionCancelsReaderAndPreservesFlag() throws Exception {
        Blocked body = new Blocked();
        HttpResponse<InputStream> response = response(body, OptionalLong.empty());
        FutureTask<Boolean> call = new FutureTask<>(() -> {
            assertThrows(IllegalStateException.class, () -> new BodyStream<>(new Ordered()).read(response, ask(10, LIMIT)));
            return Thread.currentThread().isInterrupted();
        });
        Thread caller = Thread.ofVirtual().start(call);
        try {
            assertTrue(body.waiting.await(3, TimeUnit.SECONDS));
        } finally {
            caller.interrupt();
        }
        assertTrue(call.get(2, TimeUnit.SECONDS));
        body.assertStopped();
    }

    private static BodyTail.Ask ask(int budget, Duration limit) {
        return new BodyTail.Ask(budget, System.nanoTime() + limit.toNanos(), "/TEST-log", "101");
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<InputStream> response(InputStream body, OptionalLong length) {
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        Map<String, List<String>> headers = length.isPresent()
                ? Map.of("Content-Length", List.of(Long.toString(length.getAsLong()))) : Map.of();
        when(response.headers()).thenReturn(HttpHeaders.of(headers, (name, value) -> true));
        when(response.body()).thenReturn(body);
        return response;
    }

    private static class Ordered implements CheckLogStream.Attempt<Integer> {
        private int count;
        private byte[] first;

        @Override public void accept(byte[] buffer, int length) {
            if (first == null) first = buffer;
            assertSame(first, buffer);
            assertTrue(length > 0 && length <= buffer.length && buffer.length <= 8192);
            for (int i = 0; i < length; i++) {
                if (buffer[i] != (byte) count++) throw new AssertionError("Out of order");
            }
        }

        @Override public Integer finish(Stop stop) {
            return count;
        }
    }

    private static class Generated extends InputStream {
        private final int size;
        private int position;
        private int probes;
        volatile boolean closed;

        Generated(int size) {
            this.size = size;
        }

        @Override public int read(byte[] buffer, int offset, int length) {
            assertTrue(length <= 8192);
            if (position == size) return -1;
            int count = Math.min(4093, Math.min(size - position, length));
            for (int i = 0; i < count; i++) buffer[offset + i] = (byte) position++;
            return count;
        }

        @Override public int read() throws IOException {
            probes++;
            return position == size ? -1 : position++ & 255;
        }

        @Override public void close() {
            closed = true;
        }
    }

    private static final class Blocked extends Generated {
        private final CountDownLatch waiting = new CountDownLatch(1);
        private final CountDownLatch stopped = new CountDownLatch(1);

        Blocked() {
            super(10);
        }

        @Override public int read() throws IOException {
            waiting.countDown();
            try {
                Thread.sleep(Duration.ofMinutes(1));
                throw new AssertionError("Probe never cancelled");
            } catch (InterruptedException cancelled) {
                stopped.countDown();
                throw new IOException();
            }
        }

        void assertStopped() throws InterruptedException {
            assertTrue(closed);
            assertTrue(stopped.await(2, TimeUnit.SECONDS));
        }
    }
}
