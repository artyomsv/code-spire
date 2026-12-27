package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Whether the land read says that a person set the pull request back to a draft (artyomsv/code-spire#754). */
class GitHubDraftStateTest {
    private static final String REPO = "/repos/TEST-owner/TEST-repo";
    private static final String HEAD = "b".repeat(40);
    private WireMockServer api;
    private GitHubPullRequestLander lander;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        lander = new GitHubPullRequestLander(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper()));
        api.stubFor(get(urlPathEqualTo(REPO + "/commits/" + HEAD + "/status"))
                .willReturn(okJson("{\"state\":\"pending\",\"total_count\":0,\"statuses\":[]}")));
        api.stubFor(get(urlPathEqualTo(REPO + "/commits/" + HEAD + "/check-runs"))
                .willReturn(okJson("{\"total_count\":0,\"check_runs\":[]}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    /** @param draft the field as GitHub sends it, with its comma, or nothing */
    private Boolean draftOf(String draft) {
        api.stubFor(get(urlEqualTo(REPO + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\"," + draft
                + "\"merged\":false,\"mergeable\":true,\"mergeable_state\":\"clean\",\"user\":{\"id\":900111},"
                + "\"head\":{\"sha\":\"" + HEAD + "\",\"ref\":\"TEST-head\"},"
                + "\"base\":{\"sha\":\"" + "c".repeat(40) + "\",\"ref\":\"main\"}}")));
        return lander.read(new RepoRef("TEST-owner", "TEST-repo"), 42).draft();
    }

    @Test
    void theReadSaysWhetherThePullRequestIsADraft() {
        assertEquals(Boolean.TRUE, draftOf("\"draft\":true,"));
        assertEquals(Boolean.FALSE, draftOf("\"draft\":false,"));
    }

    @Test
    void anAbsentFieldIsNotKnown() {
        assertNull(draftOf(""));
    }
}
