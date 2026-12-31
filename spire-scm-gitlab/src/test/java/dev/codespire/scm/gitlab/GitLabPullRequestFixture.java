package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

abstract class GitLabPullRequestFixture {
    static final RepoRef REPO = new RepoRef("acme", "app");
    /** GitLab addresses a project by URL-encoded {@code namespace/path}. */
    static final String MRS = "/projects/acme%2Fapp/merge_requests";

    WireMockServer wireMock;
    GitLabPullRequestSink sink;

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        sink = new GitLabPullRequestSink(new GitLabClient(
                new GitLabConfig(wireMock.baseUrl(), "TEST-token-do-not-print"),
                new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    static PullRequestSink.NewPullRequest request() {
        return new PullRequestSink.NewPullRequest("spire/run_1", "main", "[factory] fix it", "body");
    }

    static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(String body) {
        return aResponse().withHeader("Content-Type", "application/json").withBody(body);
    }

    void noExistingMergeRequest() {
        wireMock.stubFor(get(urlPathEqualTo(MRS)).willReturn(json("[]")));
    }
}
