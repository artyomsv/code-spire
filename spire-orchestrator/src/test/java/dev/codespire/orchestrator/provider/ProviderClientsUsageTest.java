package dev.codespire.orchestrator.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.http.usage.ForgeApiCounters;
import dev.codespire.http.usage.ForgeApiWindow;
import dev.codespire.orchestrator.usage.ForgeApiMeters;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each GitHub client the orchestrator builds reports under the account GitHub counts its requests against. */
class ProviderClientsUsageTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");

    private WireMockServer api;
    private ForgeApiCounters counters;
    private ProviderClients clients;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        api.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody("{\"id\":1,\"login\":\"TEST-bot\"}")));
        counters = new ForgeApiCounters();
        clients = new ProviderClients();
        clients.mapper = new ObjectMapper();
        clients.meters = ForgeApiMeters.of(counters);
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private ScmProvider account(String type, String botAccountId) {
        return new ScmProvider(UUID.randomUUID(), "TEST-account", type, api.baseUrl(), "bearer", null, "TEST-secret",
                botAccountId, true, List.of(), "TEST-bot", null, ProviderRole.REVIEWER);
    }

    private List<ForgeApiWindow.Count> counted() {
        return counters.drain(Instant.now()).counts();
    }

    private String host() {
        return "localhost:" + api.port();
    }

    @Test
    void anAccountsClientCountsUnderItsBotId() {
        clients.diffSource(account("github", "TEST-900123")).assertRepoAccessible(REPO);

        List<ForgeApiWindow.Count> counts = counted();
        assertEquals(1, counts.size());
        assertEquals("scm|" + host() + "|TEST-900123", counts.getFirst().source());
        assertEquals("/repos/{}/{}", counts.getFirst().pathTemplate());
    }

    @Test
    void anAccountWithNoBotIdYetCountsAsUnidentified() {
        clients.diffSource(account("github", "")).assertRepoAccessible(REPO);

        assertEquals("unidentified|" + host(), counted().getFirst().source());
    }

    @Test
    void theIdentityReadOfAnUnsavedAccountCountsAsUnidentified() {
        clients.identitySource("github", api.baseUrl(), "bearer", null, "TEST-secret").whoami();

        List<ForgeApiWindow.Count> counts = counted();
        assertFalse(counts.isEmpty());
        assertTrue(counts.stream().allMatch(count -> count.source().equals("unidentified|" + host())));
    }

    @Test
    void theScopeCheckOfAnUnsavedAccountCountsAsUnidentified() {
        clients.probeScopes("github", api.baseUrl(), "bearer", null, "TEST-secret", null);

        List<ForgeApiWindow.Count> counts = counted();
        assertEquals(1, counts.size());
        assertEquals("unidentified|" + host(), counts.getFirst().source());
        assertEquals("/user", counts.getFirst().pathTemplate());
    }

    /** The hourly close check reads through the read-only reader, which must pass both reads on and count them. */
    @Test
    void theCloseChecksReadsReachTheForgeAndAreCounted() {
        dev.codespire.contract.port.PullRequestLander reader = clients.pullRequestReader(account("github", "TEST-900123"));
        api.stubFor(any(anyUrl()).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("[]")));
        assertEquals(dev.codespire.contract.port.PullRequestLander.OpenPullRequests.complete(java.util.Set.of()),
                reader.openPullRequests(REPO));
        api.stubFor(any(anyUrl()).willReturn(aResponse().withHeader("Content-Type", "application/json")
                .withBody("{\"number\":7,\"state\":\"closed\",\"merged\":true}")));
        assertEquals(dev.codespire.contract.port.PullRequestLander.PullRequestPhase.MERGED, reader.phaseOf(REPO, 7));

        assertEquals(java.util.Set.of("/repos/{}/{}/pulls", "/repos/{}/{}/pulls/{}"),
                counted().stream().map(ForgeApiWindow.Count::pathTemplate).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void aFactoryBuiltByHandWithNoCountersStillReads() {
        clients.meters = ForgeApiMeters.NONE;

        clients.diffSource(account("github", "TEST-900123")).assertRepoAccessible(REPO);

        assertTrue(counted().isEmpty());
    }
}
