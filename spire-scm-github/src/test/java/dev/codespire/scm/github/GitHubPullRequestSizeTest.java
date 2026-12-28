package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestHeading;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.Size;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class GitHubPullRequestSizeTest {
    private static final String REPO = "/repos/TEST-owner/TEST-repo";
    private static final String HEAD = "b".repeat(40);
    private static final String COUNTS = "\"additions\":12,\"deletions\":3,\"changed_files\":4,\"commits\":2";
    private WireMockServer api;
    private GitHubPullRequestLander lander;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        lander = new GitHubPullRequestLander(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper()));
        api.stubFor(get(urlPathEqualTo(REPO + "/commits/" + HEAD + "/status")).willReturn(okJson("{\"total_count\":0,\"statuses\":[]}")));
        api.stubFor(get(urlPathEqualTo(REPO + "/commits/" + HEAD + "/check-runs")).willReturn(okJson("{\"total_count\":0,\"check_runs\":[]}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private Size read(String more) {
        return state(more).size();
    }

    private LandState state(String more) {
        api.stubFor(get(urlPathEqualTo(REPO + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\",\"merged\":false,"
                + "\"head\":{\"sha\":\"" + HEAD + "\",\"ref\":\"TEST-head\"},\"base\":{\"sha\":\"" + "c".repeat(40) + "\",\"ref\":\"main\"}"
                + more + "}")));
        return lander.read(new RepoRef("TEST-owner", "TEST-repo"), 42);
    }

    /** The pull request, its statuses and its check runs: the size asks for nothing of its own. */
    @Test
    void aPullRequestReadCarriesItsSizeWithoutAnotherRequest() {
        assertEquals(new Size(12, 3, 4, 2, Instant.EPOCH), read("," + COUNTS + ",\"created_at\":\"1970-01-01T00:00:00Z\""));
        assertEquals(3, api.findAll(anyRequestedFor(anyUrl())).size());
    }

    @Test
    void aPullRequestReadCarriesItsTitleAndTheTimeOfItsMerge() {
        assertEquals(new PullRequestHeading("TEST-title", Instant.EPOCH), state(",\"title\":\"TEST-title\",\"merged_at\":\"1970-01-01T00:00:00Z\"").heading());
        assertEquals(new PullRequestHeading(null, null), state(",\"title\":null,\"merged_at\":null").heading());
        assertEquals("PullRequestHeading[mergedAt=null]", new PullRequestHeading("TEST-title", null).toString());
    }

    /** The page of a finished pull request shows no checks, so an account that may not read them is still answered. */
    @Test
    void aReadForDisplayAsksForThePullRequestOnly() {
        state(",\"title\":\"TEST-title\"");
        api.resetRequests();
        LandState shown = lander.readForDisplay(new RepoRef("TEST-owner", "TEST-repo"), 42);
        assertEquals("TEST-title", shown.heading().title());
        assertNull(shown.checks());
        assertEquals(1, api.findAll(anyRequestedFor(anyUrl())).size());
    }

    @Test
    void anAnswerWithoutACountHasNoSize() {
        assertNull(read(""));
        assertNull(read(",\"additions\":12,\"deletions\":3,\"changed_files\":4"));
    }

    @Test
    void anUnreadableTimeLeavesOnlyTheTimeOut() {
        assertEquals(new Size(12, 3, 4, 2, null), read("," + COUNTS + ",\"created_at\":\"TEST-time\""));
    }
}
