package dev.codespire.orchestrator.context;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.http.usage.ForgeApiCounters;
import dev.codespire.http.usage.ForgeApiWindow;
import dev.codespire.orchestrator.usage.ForgeApiMeters;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A key is checked before its provider is saved: its GitHub requests are counted, under no account. */
class ContextKeyValidatorUsageTest {

    private WireMockServer api;
    private ForgeApiCounters counters;
    private ContextKeyValidator validator;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        api.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody("{\"login\":\"TEST-bot\"}")));
        counters = new ForgeApiCounters();
        validator = new ContextKeyValidator();
        validator.mapper = new ObjectMapper();
        validator.meters = ForgeApiMeters.of(counters);
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private List<ForgeApiWindow.Count> counted() {
        return counters.drain(Instant.now()).counts();
    }

    @Test
    void aGitHubIssuesKeyCheckCountsAsUnidentified() {
        validator.check("github-issues", api.baseUrl(), "bearer", null, "TEST-secret");

        List<ForgeApiWindow.Count> counts = counted();
        assertEquals(1, counts.size());
        assertEquals("unidentified|localhost:" + api.port(), counts.getFirst().source());
        assertEquals("/user", counts.getFirst().pathTemplate());
    }

    @Test
    void aGitHubCodeKeyCheckCountsAsUnidentifiedWithNoFileName() {
        validator.check("code", "github", api.baseUrl(), "bearer", null, "TEST-secret");

        List<ForgeApiWindow.Count> counts = counted();
        assertEquals(1, counts.size());
        assertEquals("/repos/{}/{}/contents/{}", counts.getFirst().pathTemplate());
    }

    @Test
    void aJiraKeyCheckCountsNothing() {
        validator.check("jira", api.baseUrl(), "basic", "TEST-user", "TEST-secret");

        assertTrue(counted().isEmpty());
    }
}
