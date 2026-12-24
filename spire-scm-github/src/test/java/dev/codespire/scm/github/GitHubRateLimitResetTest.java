package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.http.HttpRateLimit;
import dev.codespire.http.usage.ForgeApiMeter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A refused call carries the time the account's window opens again, for a caller that can wait that long. */
class GitHubRateLimitResetTest {

    private WireMockServer api;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private GitHubApiException refused() {
        GitHubClient client = new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"),
                new ObjectMapper(), ForgeApiMeter.NONE);
        return assertThrows(GitHubApiException.class, () -> client.getJson("/repos/TEST-owner/TEST-repo"));
    }

    @Test
    void aSpentWindowKeepsItsResetTime() {
        Instant reset = Instant.ofEpochSecond(Instant.now().getEpochSecond() + 1800);
        api.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(403).withHeader("x-ratelimit-remaining", "0")
                .withHeader("x-ratelimit-reset", Long.toString(reset.getEpochSecond()))));

        GitHubApiException refused = refused();

        assertTrue(refused.isRateLimited());
        assertNull(refused.retryAfterSeconds(), "the forge named no wait in seconds");
        assertEquals(Optional.of(reset), HttpRateLimit.until(refused));
    }

    @Test
    void aRefusalForAMissingPermissionCarriesNoTime() {
        api.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(403).withHeader("x-ratelimit-remaining", "4000")));

        assertEquals(Optional.empty(), HttpRateLimit.until(refused()));
    }
}
