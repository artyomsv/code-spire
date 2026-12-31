package dev.codespire.scm.github;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Timeout(10)
class BodyTailDeadlineTest {
    private static final String PATH = "/TEST-log?signature=TEST-secret";
    private static final byte[] MARKER = "TEST-private-body".getBytes(StandardCharsets.UTF_8);
    private static final Duration LIMIT = Duration.ofMillis(500);
    @RegisterExtension
    final BodyTailWarnings warnings = new BodyTailWarnings();

    @ParameterizedTest
    @CsvSource({"9000, 9000", "-2, unknown", "9223372036854775808, unknown", "TEST-invalid, unknown"})
    void blockedReadExpiresAndCountsBytesOutsideTheRingEvenWithInvalidLength(String header, String expected)
            throws Exception {
        SlowBody body = new SlowBody(Duration.ofMinutes(1));
        HttpResponse<InputStream> response = response(body, Map.of("Content-Length", List.of(header)));
        assertThrows(BodyTail.Expired.class, () -> BodyTail.read(response, ask(LIMIT)));
        body.assertStopped();
        assertWarning(MARKER.length, expected);
    }

    @Test
    void newBytesCannotRestartTheClock() throws Exception {
        SlowBody body = new SlowBody(Duration.ofMillis(20));
        HttpResponse<InputStream> response = response(body, Map.of());
        assertThrows(BodyTail.Expired.class, () -> BodyTail.read(response, ask(LIMIT)));
        body.assertStopped();
        assertTrue(body.chunks > 1);
        assertEquals(1, warnings.size());
        assertTrue(warnings.message(0).matches(
                "GitHub job log body deadline expired: job=101 version=HTTP_2 status=206 bytes=[1-9][0-9]+ Content-Length=unknown"));
    }

    @Test
    void cancellationReleasesTheReaderWithoutReportingExpiry() throws Exception {
        SlowBody body = new SlowBody(Duration.ofMinutes(1));
        HttpResponse<InputStream> response = response(body, Map.of());
        FutureTask<Boolean> cancelled = new FutureTask<>(() -> interruptedRead(response));
        Thread caller = Thread.ofVirtual().start(cancelled);
        try {
            assertTrue(body.waiting.await(3, TimeUnit.SECONDS));
        } finally {
            caller.interrupt();
        }
        assertTrue(cancelled.get());
        body.assertStopped();
        assertEquals(0, warnings.size());
    }

    private static boolean interruptedRead(HttpResponse<InputStream> response) {
        assertThrows(IllegalStateException.class, () -> BodyTail.read(response, ask(Duration.ofSeconds(30))));
        return Thread.currentThread().isInterrupted();
    }

    private static BodyTail.Ask ask(Duration limit) {
        return new BodyTail.Ask(3, System.nanoTime() + limit.toNanos(), PATH, "101");
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<InputStream> response(InputStream body, Map<String, List<String>> headers) {
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.body()).thenReturn(body);
        when(response.headers()).thenReturn(HttpHeaders.of(headers, (name, value) -> true));
        when(response.statusCode()).thenReturn(206);
        when(response.version()).thenReturn(HttpClient.Version.HTTP_2);
        return response;
    }

    private void assertWarning(int bytes, String length) {
        assertEquals(1, warnings.size());
        assertEquals("GitHub job log body deadline expired: job=101 version=HTTP_2 status=206 bytes=" + bytes
                + " Content-Length=" + length, warnings.message(0));
    }

    private static final class SlowBody extends InputStream {
        private final CountDownLatch waiting = new CountDownLatch(1);
        private final Duration pause;
        private volatile Thread reader;
        private volatile boolean closed;
        private volatile int chunks;

        SlowBody(Duration pause) {
            this.pause = pause;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            reader = Thread.currentThread();
            if (chunks > 0) pause();
            System.arraycopy(MARKER, 0, buffer, offset, MARKER.length);
            chunks++;
            return MARKER.length;
        }

        private void pause() throws IOException {
            waiting.countDown();
            try {
                Thread.sleep(pause);
            } catch (InterruptedException interrupted) {
                throw new IOException("TEST-private-error");
            }
        }

        @Override public int read() {
            throw new AssertionError("unexpected cap probe");
        }

        @Override public void close() {
            closed = true;
        }

        void assertStopped() throws InterruptedException {
            assertTrue(closed);
            assertTrue(reader.join(Duration.ofSeconds(2)));
        }
    }
}
