package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.http.usage.ForgeApiCall;
import dev.codespire.http.usage.ForgeApiMeter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every request to the API host is reported once, with a template and never a name. */
class GitHubClientUsageTest {

    private static final String SOURCE = "scm|localhost|TEST-1";

    private WireMockServer api;
    private WireMockServer storage;
    private final List<ForgeApiCall> seen = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        storage = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        storage.start();
    }

    @AfterEach
    void stop() {
        api.stop();
        storage.stop();
    }

    private GitHubClient client(String baseUrl, ForgeApiMeter meter) {
        return new GitHubClient(new GitHubConfig(baseUrl, "TEST-token", "TEST-secret"), new ObjectMapper(), meter);
    }

    private GitHubClient client() {
        return client(api.baseUrl(), new ForgeApiMeter(seen::add, SOURCE));
    }

    @Test
    void anAnsweredReadIsReportedWithItsTemplateAndBucket() {
        api.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/pulls/5")).willReturn(aResponse().withStatus(200)
                .withHeader("x-ratelimit-resource", "core").withHeader("x-ratelimit-limit", "5000")
                .withHeader("x-ratelimit-remaining", "4990").withHeader("x-ratelimit-used", "10")
                .withHeader("x-ratelimit-reset", "1797000000").withBody("{\"number\":5}")));

        client().getJson("/repos/TEST-owner/TEST-repo/pulls/5");

        assertEquals(1, seen.size());
        ForgeApiCall call = seen.getFirst();
        assertEquals(SOURCE, call.source());
        assertEquals("GET", call.method());
        assertEquals("/repos/{}/{}/pulls/{}", call.pathTemplate());
        assertEquals(200, call.status());
        assertFalse(call.limited());
        assertEquals(4990, call.snapshot().remaining());
    }

    @Test
    void aRefusedWriteIsReportedAsLimitedAndStillThrowsARateLimit() {
        api.stubFor(post(urlEqualTo("/repos/TEST-owner/TEST-repo/issues/5/comments")).willReturn(aResponse()
                .withStatus(403).withHeader("Retry-After", "60").withBody("{\"message\":\"slow down\"}")));

        GitHubApiException refused = assertThrows(GitHubApiException.class,
                () -> client().postJson("/repos/TEST-owner/TEST-repo/issues/5/comments", Map.of("body", "TEST")));

        assertTrue(refused.isRateLimited());
        assertEquals(1, seen.size());
        assertTrue(seen.getFirst().limited());
        assertEquals(60, seen.getFirst().retryAfterSeconds());
        assertEquals("/repos/{}/{}/issues/{}/comments", seen.getFirst().pathTemplate());
    }

    @Test
    void aRefusalNamedOnlyInTheBodyIsReportedAsLimited() {
        api.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(403)
                .withBody("{\"message\":\"API rate limit exceeded for user ID 1.\"}")));

        assertThrows(GitHubApiException.class, () -> client().getJson("/user"));

        assertTrue(seen.getFirst().limited());
    }

    @Test
    void aPlainRefusalIsNotReportedAsLimited() {
        api.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(403)
                .withBody("{\"message\":\"Resource not accessible by personal access token\"}")));

        assertThrows(GitHubApiException.class, () -> client().getJson("/user"));

        assertFalse(seen.getFirst().limited());
    }

    @Test
    void aRedirectHopToAnotherHostIsNotCounted() {
        // Another port is another origin: the token is not sent there, and GitHub does not count the hop.
        storage.stubFor(get(urlEqualTo("/TEST-blob")).willReturn(aResponse().withStatus(200).withBody("{}")));
        api.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/actions/jobs/7/logs")).willReturn(aResponse()
                .withStatus(302).withHeader("Location", "http://localhost:" + storage.port() + "/TEST-blob")));

        client().getJson("/repos/TEST-owner/TEST-repo/actions/jobs/7/logs");

        assertEquals(1, seen.size());
        assertEquals(302, seen.getFirst().status());
        assertEquals("/repos/{}/{}/actions/jobs/{}/logs", seen.getFirst().pathTemplate());
    }

    @Test
    void anEnterpriseBasePathIsNotPartOfTheTemplate() {
        api.stubFor(get(urlEqualTo("/api/v3/user")).willReturn(aResponse().withStatus(200).withBody("{}")));

        client(api.baseUrl() + "/api/v3", new ForgeApiMeter(seen::add, SOURCE)).getJson("/user");

        assertEquals("/user", seen.getFirst().pathTemplate());
    }

    @Test
    void aCountingFaultNeverFailsTheRequest() {
        api.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(200).withBody("{\"login\":\"TEST\"}")));
        ForgeApiMeter broken = new ForgeApiMeter(call -> {
            throw new IllegalStateException("TEST-counter-fault");
        }, SOURCE);

        assertEquals("TEST", client(api.baseUrl(), broken).getJson("/user").path("login").asText());
    }

    @Test
    void aRequestWithNoResponseIsReportedAndStillFails() {
        String deadBaseUrl = api.baseUrl();
        api.stop();

        assertThrows(UncheckedIOException.class,
                () -> client(deadBaseUrl, new ForgeApiMeter(seen::add, SOURCE)).getJson("/user"));

        assertEquals(1, seen.size());
        assertEquals(0, seen.getFirst().status());
        assertNull(seen.getFirst().snapshot());
    }

    @Test
    void theTwoArgumentClientCountsNothingAndStillWorks() {
        api.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(200).withBody("{\"login\":\"TEST\"}")));
        GitHubClient plain = new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"),
                new ObjectMapper());

        assertEquals("TEST", plain.getJson("/user").path("login").asText());
        assertTrue(seen.isEmpty());
    }
}
