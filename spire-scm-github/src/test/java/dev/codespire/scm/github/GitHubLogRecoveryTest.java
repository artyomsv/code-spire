package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.http.usage.ForgeApiMeter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(15)
class GitHubLogRecoveryTest {
    private static final String PATH = "/repos/TEST-owner/TEST-repo/actions/jobs/101/logs";
    private static final RawLogServer.Request GET = new RawLogServer.Request("GET " + PATH + " HTTP/1.1", "Bearer TEST-token");
    private static final String OK = "HTTP/1.1 200 OK\r\nConnection: close\r\n";
    private static final String PARTIAL = "TEST-private-body";
    private static final String STALL = OK + "Content-Length: 9000\r\n\r\n" + PARTIAL;
    private static final String COMPLETE = OK + "Content-Length: 12\r\n\r\nTEST-€éOK";
    private static final LogTail RESULT = new LogTail("éOK", true, 12L);
    private static final Duration BODY = Duration.ofMillis(750);
    private static final GitHubLogDownload.Limits LIMITS = new GitHubLogDownload.Limits(Duration.ofSeconds(4), BODY);
    private final Logger logger = Logger.getLogger(BodyTail.class.getName());
    private final List<LogRecord> warnings = new CopyOnWriteArrayList<>();
    private final Handler capture = new Handler() {
        @Override public void publish(LogRecord record) {
            if (record.getLevel() == Level.WARNING) warnings.add(record);
        }
        @Override public void flush() {}
        @Override public void close() {}
    };

    @BeforeEach
    void listen() {
        logger.addHandler(capture);
    }

    @AfterEach
    void detach() {
        logger.removeHandler(capture);
    }

    @Test
    void onlyTheFreshResponseSuppliesTheUtf8TailAndSize() throws Exception {
        try (RawLogServer api = new RawLogServer(STALL, COMPLETE)) {
            GitHubClient client = client(api);
            long start = System.nanoTime();
            // The five-byte cut starts inside the euro sign.
            assertEquals(RESULT, client.getTail(PATH, 5, LIMITS));
            assertElapsed(start, BODY);
            assertEquals(List.of(GET, GET), api.requests());
            assertWarnings("9000");
        }
    }

    @Test
    void twoStallsFailBeforeTheSharedDeadlineWithoutReturningEitherPartialTail() throws Exception {
        try (RawLogServer api = new RawLogServer(STALL, OK + "\r\n" + PARTIAL)) {
            GitHubClient client = client(api);
            long start = System.nanoTime();
            assertStatus(client, LIMITS, 408);
            assertElapsed(start, BODY.multipliedBy(2));
            assertEquals(List.of(GET, GET), api.requests());
            assertWarnings("9000", "unknown");
        }
    }

    @Test
    void exhaustedTotalBudgetPreventsReplay() throws Exception {
        try (RawLogServer api = new RawLogServer(STALL, COMPLETE)) {
            assertStatus(client(api), new GitHubLogDownload.Limits(Duration.ofSeconds(1), BodyTail.BODY_LIMIT), 408);
            assertEquals(List.of(GET), api.requests());
            assertWarnings("9000");
        }
    }

    @Test
    void aCompleteLogNeedsOneGet() throws Exception {
        try (RawLogServer api = new RawLogServer(COMPLETE)) {
            assertEquals(RESULT, client(api).getTail(PATH, 5, LIMITS));
            assertEquals(List.of(GET), api.requests());
            assertWarnings();
        }
    }

    @Test
    void malformedChunkFailsWithoutRetry() throws Exception {
        String broken = OK + "Transfer-Encoding: chunked\r\n\r\nZ\r\nTEST-malformed\r\n";
        try (RawLogServer api = new RawLogServer(broken, COMPLETE)) {
            GitHubClient client = client(api);
            assertThrows(UncheckedIOException.class, () -> client.getTail(PATH, 5, LIMITS));
            assertEquals(List.of(GET), api.requests());
            assertWarnings();
        }
    }

    @Test
    void aServer408IsNotALocalBodyExpiry() throws Exception {
        try (RawLogServer api = new RawLogServer("HTTP/1.1 408 Request Timeout\r\nContent-Length: 0\r\n\r\n", COMPLETE)) {
            assertStatus(client(api), LIMITS, 408);
            assertEquals(List.of(GET), api.requests());
            assertWarnings();
        }
    }

    @Test
    void interruptAfterTheClientReceivesHeadersStopsTheRead() throws Exception {
        try (RawLogServer api = new RawLogServer(STALL, COMPLETE)) {
            CountDownLatch headers = new CountDownLatch(1);
            GitHubClient client = new GitHubClient(config(api), new ObjectMapper(),
                    new ForgeApiMeter(call -> headers.countDown(), "TEST-source"));
            FutureTask<Boolean> read = new FutureTask<>(() -> {
                assertThrows(IllegalStateException.class, () -> client.getTail(PATH, 5));
                return Thread.currentThread().isInterrupted();
            });
            Thread caller = Thread.ofVirtual().start(read);
            try {
                assertTrue(headers.await(3, TimeUnit.SECONDS));
            } finally {
                caller.interrupt();
            }
            assertTrue(read.get(2, TimeUnit.SECONDS));
            assertEquals(List.of(GET), api.requests());
            assertWarnings();
        }
    }

    @Test
    void eachAttemptObtainsItsOwnSignedLocationWithoutForwardingTheToken() throws Exception {
        String first = "/TEST-log?signature=TEST-first";
        String second = "/TEST-log?signature=TEST-second";
        try (RawLogServer storage = new RawLogServer(STALL, COMPLETE);
             RawLogServer api = new RawLogServer(redirect(storage.url() + first), redirect(storage.url() + second))) {
            assertEquals(RESULT, client(api).getTail(PATH, 5, LIMITS));
            assertEquals(List.of(GET, GET), api.requests());
            assertEquals(List.of(new RawLogServer.Request("GET " + first + " HTTP/1.1", null),
                    new RawLogServer.Request("GET " + second + " HTTP/1.1", null)), storage.requests());
            assertWarnings("9000");
        }
    }

    @Test
    void unsafeRedirectsAreRefusedOnEitherAttempt() throws Exception {
        try (RawLogServer storage = new RawLogServer(COMPLETE)) {
            String unsafe = redirect(storage.url().replace("127.0.0.1", "localhost") + "/TEST-private");
            try (RawLogServer api = new RawLogServer(unsafe)) {
                assertStatus(client(api), LIMITS, 302);
                assertEquals(List.of(GET), api.requests());
                assertWarnings();
            }
            try (RawLogServer api = new RawLogServer(STALL, unsafe)) {
                assertStatus(client(api), LIMITS, 302);
                assertEquals(List.of(GET, GET), api.requests());
                assertWarnings("9000");
            }
            assertTrue(storage.requests().isEmpty());
        }
    }

    private static String redirect(String location) {
        return "HTTP/1.1 302 Found\r\nConnection: close\r\nContent-Length: 0\r\nLocation: " + location + "\r\n\r\n";
    }

    private static GitHubConfig config(RawLogServer api) {
        return new GitHubConfig(api.url(), "TEST-token", "TEST-secret");
    }

    private static GitHubClient client(RawLogServer api) {
        return new GitHubClient(config(api), new ObjectMapper());
    }

    private static void assertStatus(GitHubClient client, GitHubLogDownload.Limits limits, int status) {
        GitHubApiException failure = assertThrows(GitHubApiException.class, () -> client.getTail(PATH, 5, limits));
        assertEquals(status, failure.status());
    }

    private static void assertElapsed(long start, Duration minimum) {
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(elapsed.compareTo(minimum) >= 0 && elapsed.compareTo(LIMITS.total()) < 0, elapsed::toString);
    }

    private void assertWarnings(String... lengths) {
        assertEquals(lengths.length, warnings.size());
        for (int i = 0; i < lengths.length; i++) {
            LogRecord warning = warnings.get(i);
            assertEquals("GitHub job log body deadline expired: version=HTTP_1_1 status=200 bytes="
                    + PARTIAL.length() + " Content-Length=" + lengths[i], warning.getMessage());
            assertNull(warning.getThrown());
            assertTrue(warning.getParameters() == null || warning.getParameters().length == 0);
        }
    }
}
