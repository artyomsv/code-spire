package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Result;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(15)
class GitHubLogStreamTest {
    private static final String PATH = "/repos/TEST-owner/TEST-repo/actions/jobs/101/logs";
    private static final String OK = "HTTP/1.1 200 OK\r\nConnection: close\r\n";
    private static final String STALL = OK + "Content-Length: 9000\r\n\r\nTEST-private-body";
    private static final String COMPLETE = OK + "Content-Length: 4\r\n\r\nTEST";
    private static final GitHubLogDownload.Limits LIMITS =
            new GitHubLogDownload.Limits(Duration.ofSeconds(5), Duration.ofMillis(750));
    @RegisterExtension
    final BodyTailWarnings warnings = new BodyTailWarnings();

    @Test
    void invalidHandlesNeverOpenAnAttempt() throws Exception {
        try (RawLogServer api = new RawLogServer()) {
            GitHubDiffSource source = new GitHubDiffSource(client(api));
            for (String handle : new String[]{null, "../TEST", "123456789012345678901"}) {
                assertEquals(Result.unavailable(), source.streamCheckLog(request(handle, 10), () -> {
                    throw new AssertionError("Unexpected attempt");
                }));
            }
            assertTrue(api.requests().isEmpty());
        }
    }

    @Test
    void followsStorageRedirectWithoutCredentialsAndProbesOnlyAtTheChunkedBoundary() throws Exception {
        String chunks = OK + "Transfer-Encoding: chunked\r\n\r\n1\r\nT\r\n3\r\nEST\r\n0\r\n\r\n";
        try (RawLogServer storage = new RawLogServer(chunks, chunks);
             RawLogServer api = new RawLogServer(redirect(storage), redirect(storage))) {
            GitHubDiffSource source = new GitHubDiffSource(client(api));
            assertEquals(new Result<>(Stop.EOF, OptionalLong.of(4), 4),
                    source.streamCheckLog(request("101", 4), Count::new));
            assertEquals(new Result<>(Stop.SIZE, OptionalLong.empty(), 3),
                    source.streamCheckLog(request("101", 3), Count::new));
            RawLogServer.Request origin = new RawLogServer.Request("GET " + PATH + " HTTP/1.1", "Bearer TEST-token");
            RawLogServer.Request hop = new RawLogServer.Request("GET /TEST-log HTTP/1.1", null);
            assertEquals(List.of(origin, origin), api.requests());
            assertEquals(List.of(hop, hop), storage.requests());
        }
    }

    @Test
    void successfulRetryReplacesAllEarlierProgress() throws Exception {
        try (RawLogServer api = new RawLogServer(STALL, COMPLETE)) {
            AtomicInteger starts = new AtomicInteger();
            Result<Integer> result = download(api, LIMITS).stream(100, () -> {
                starts.incrementAndGet();
                return new Count();
            });
            assertEquals(new Result<>(Stop.EOF, OptionalLong.of(4), 4), result);
            assertEquals(2, starts.get());
            assertEquals(2, api.requests().size());
            assertEquals(1, warnings.size());
            assertTrue(warnings.message(0).matches("GitHub job log body deadline expired: job=101 version=HTTP_1_1"
                    + " status=200 bytes=17 Content-Length=9000"));
        }
    }

    @Test
    void twoStallsKeepOnePrefixWithinTheOriginalDeadline() throws Exception {
        Duration total = Duration.ofSeconds(3);
        Duration body = Duration.ofSeconds(2);
        try (RawLogServer api = new RawLogServer(STALL, OK + "\r\nTEST")) {
            GitHubLogDownload download = download(api, new GitHubLogDownload.Limits(total, body));
            long start = System.nanoTime();
            Result<Integer> result = download.stream(100, Count::new);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(elapsed.compareTo(body.multipliedBy(2)) < 0, elapsed::toString);
            assertEquals(new Result<>(Stop.TIME, OptionalLong.of(9000), 17), result);
            assertEquals(2, api.requests().size());
            assertEquals(2, warnings.size());
        }
    }

    @Test
    void headerTimeoutDoesNotStartOrRetryABody() throws Exception {
        try (RawLogServer api = new RawLogServer("", COMPLETE)) {
            GitHubClient client = client(api).withRequestLimit(Duration.ofMillis(750));
            GitHubLogDownload download = new GitHubLogDownload(client, PATH, LIMITS, "101");
            assertEquals(new Result<>(Stop.TIME, OptionalLong.empty(), null), download.stream(100, Count::new));
            assertEquals(1, api.requests().size());
            assertEquals(0, warnings.size());
        }
    }

    @Test
    void partialResponseCannotStandInForTheWholeLog() throws Exception {
        String partial = "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 10-13/14\r\n"
                + "Content-Length: 4\r\n\r\nTEST";
        try (RawLogServer api = new RawLogServer(partial)) {
            GitHubApiException failure = assertThrows(GitHubApiException.class,
                    () -> download(api, LIMITS).stream(100, Count::new));
            assertEquals(206, failure.status());
            assertEquals(1, api.requests().size());
        }
    }

    @Test
    void serverTimeoutRemainsARefusal() throws Exception {
        try (RawLogServer api = new RawLogServer("HTTP/1.1 408 Request Timeout\r\nContent-Length: 0\r\n\r\n", COMPLETE)) {
            GitHubApiException failure = assertThrows(GitHubApiException.class,
                    () -> download(api, LIMITS).stream(100, Count::new));
            assertEquals(408, failure.status());
            assertEquals(1, api.requests().size());
        }
    }

    private static String redirect(RawLogServer storage) {
        return "HTTP/1.1 302 Found\r\nConnection: close\r\nLocation: " + storage.url() + "/TEST-log\r\nContent-Length: 0\r\n\r\n";
    }

    private static GitHubClient client(RawLogServer api) {
        return new GitHubClient(new GitHubConfig(api.url(), "TEST-token", "TEST-secret"), new ObjectMapper());
    }

    private static GitHubLogDownload download(RawLogServer api, GitHubLogDownload.Limits limits) {
        return new GitHubLogDownload(client(api), PATH, limits, "101");
    }

    private static CheckLogStream.Request request(String handle, int budget) {
        return new CheckLogStream.Request(new RepoRef("TEST-owner", "TEST-repo"),
                new CheckRun("TEST-job", "failure", handle), budget);
    }

    private static final class Count implements CheckLogStream.Attempt<Integer> {
        private int count;

        @Override public void accept(byte[] buffer, int length) {
            count += length;
        }

        @Override public Integer finish(Stop stop) {
            return count;
        }
    }
}
