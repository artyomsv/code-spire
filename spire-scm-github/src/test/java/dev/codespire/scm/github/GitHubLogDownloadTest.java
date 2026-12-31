package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(15)
class GitHubLogDownloadTest {
    private static final String PATH = "/TEST-log";
    private static final Duration SHORT = Duration.ofMillis(500);
    private final WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private GitHubClient client;

    @BeforeEach
    void start() {
        server.start();
        client = new GitHubClient(new GitHubConfig(server.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper());
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void anExpiredBudgetSendsNothing() {
        assertEquals(Duration.ofSeconds(5), BodyTail.BODY_LIMIT);
        GitHubApiException failure = assertThrows(GitHubApiException.class,
                () -> client.getTail(PATH, 4, Duration.ZERO));
        assertEquals(408, failure.status());
        server.verify(0, getRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    void totalBudgetBoundsTheRedirectedHeaderWait() {
        server.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(302).withHeader("Location", "/TEST-hop")));
        server.stubFor(get(urlEqualTo("/TEST-hop")).willReturn(aResponse().withFixedDelay(4000)));
        expectTimeout(client, new GitHubLogDownload.Limits(Duration.ofSeconds(1), BodyTail.BODY_LIMIT));
        server.verify(1, getRequestedFor(urlEqualTo("/TEST-hop")));
    }

    @Test
    void redirectLookupCannotOutliveTheDownloadBudgetOrSendAnotherGet() throws Exception {
        String host = "localhost".equals(client.baseUri.getHost()) ? "127.0.0.1" : "localhost";
        String hop = "http://" + host + ":" + server.port() + "/TEST-hop";
        server.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(302).withHeader("Location", hop)));
        CountDownLatch stopped = new CountDownLatch(1);
        GitHubRedirects redirects = new GitHubRedirects(client.baseUri, "GET", PATH, name -> stallLookup(stopped));
        GitHubLogDownload.Limits limits = new GitHubLogDownload.Limits(Duration.ofSeconds(1), BodyTail.BODY_LIMIT);
        GitHubLogDownload download = new GitHubLogDownload(client, PATH, limits, "101");
        GitHubApiException failure = assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                assertThrows(GitHubApiException.class, () -> download.read(4, redirects)));
        assertEquals(408, failure.status());
        assertTrue(stopped.await(1, TimeUnit.SECONDS));
        server.verify(0, getRequestedFor(urlEqualTo("/TEST-hop")));
    }

    private static InetAddress[] stallLookup(CountDownLatch stopped) {
        try {
            Thread.sleep(Duration.ofSeconds(10));
        } catch (InterruptedException cancelled) {
            stopped.countDown();
        }
        return new InetAddress[0];
    }

    @Test
    void aShorterRequestLimitStillBoundsHeaders() {
        server.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withFixedDelay(4000)));
        expectTimeout(client.withRequestLimit(SHORT), new GitHubLogDownload.Limits(BodyTail.DEADLINE, BodyTail.BODY_LIMIT));
        server.verify(1, getRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    void shorterTotalBudgetAlsoBoundsTheBody() {
        slowBody();
        expectTimeout(client, new GitHubLogDownload.Limits(SHORT, BodyTail.BODY_LIMIT));
    }

    @Test
    void theBodyCanExpireWhileTheTotalBudgetStillHasTime() {
        slowBody();
        expectTimeout(client, new GitHubLogDownload.Limits(BodyTail.DEADLINE, SHORT));
    }

    private void slowBody() {
        server.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withBody("TEST-data".repeat(1000))
                .withChunkedDribbleDelay(40, 4000)));
    }

    private static void expectTimeout(GitHubClient client, GitHubLogDownload.Limits limits) {
        GitHubApiException failure = assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                assertThrows(GitHubApiException.class, () -> client.getTail(PATH, 4, limits)));
        assertEquals(408, failure.status());
    }
}
