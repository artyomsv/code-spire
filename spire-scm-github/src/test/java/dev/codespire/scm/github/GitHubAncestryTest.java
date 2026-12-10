package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Whether the last reviewed head is still in the branch's history (round-aware re-review, spec §2). */
class GitHubAncestryTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";
    private static final String HEAD = "2222222222222222222222222222222222222222";

    private WireMockServer wireMock;
    private GitHubDiffSource source;
    private final RepoRef repo = new RepoRef("ws", "repo");

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        source = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig(wireMock.baseUrl(), "test-token", "unused"), new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    private void compareAnswers(int status, String body) {
        wireMock.stubFor(get(urlPathEqualTo("/repos/ws/repo/compare/" + PRIOR + "..." + HEAD))
                .willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json")
                        .withBody(body)));
    }

    @Test
    void thePriorHeadAsTheMergeBaseIsAnAncestor() {
        compareAnswers(200, "{\"status\":\"ahead\",\"merge_base_commit\":{\"sha\":\"" + PRIOR + "\"}}");
        assertEquals(Optional.of(true), source.isAncestor(repo, PRIOR, HEAD));
    }

    @Test
    void anotherMergeBaseIsNotAnAncestor() {
        compareAnswers(200, "{\"status\":\"diverged\",\"merge_base_commit\":{\"sha\":\"" + "3".repeat(40) + "\"}}");
        assertEquals(Optional.of(false), source.isAncestor(repo, PRIOR, HEAD));
    }

    /** Review of PR #531: a success with no merge base is not proof of divergence. */
    @Test
    void noMergeBaseIsUnknown() {
        compareAnswers(200, "{\"status\":\"ahead\"}");
        assertEquals(Optional.empty(), source.isAncestor(repo, PRIOR, HEAD));
    }

    @Test
    void aCommitTheForgeNoLongerHasIsNotAnAncestor() {
        compareAnswers(404, "{\"message\":\"Not Found\"}");
        assertEquals(Optional.of(false), source.isAncestor(repo, PRIOR, HEAD));
    }
}
