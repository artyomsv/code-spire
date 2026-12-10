package dev.codespire.scm.gitlab;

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
class GitLabAncestryTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";
    private static final String HEAD = "2222222222222222222222222222222222222222";

    private WireMockServer wireMock;
    private GitLabDiffSource source;
    private final RepoRef repo = new RepoRef("ws", "repo");

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        source = new GitLabDiffSource(new GitLabClient(new GitLabConfig(wireMock.baseUrl(), "test-token"),
                new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    private void mergeBaseAnswers(int status, String body) {
        wireMock.stubFor(get(urlPathEqualTo("/projects/ws%2Frepo/repository/merge_base"))
                .willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json")
                        .withBody(body)));
    }

    @Test
    void thePriorHeadAsTheMergeBaseIsAnAncestor() {
        mergeBaseAnswers(200, "{\"id\":\"" + PRIOR + "\"}");
        assertEquals(Optional.of(true), source.isAncestor(repo, PRIOR, HEAD));
    }

    @Test
    void anotherMergeBaseIsNotAnAncestor() {
        mergeBaseAnswers(200, "{\"id\":\"" + "3".repeat(40) + "\"}");
        assertEquals(Optional.of(false), source.isAncestor(repo, PRIOR, HEAD));
    }

    @Test
    void aCommitGitLabCannotFindIsNotAnAncestor() {
        mergeBaseAnswers(404, "{\"message\":\"404 Commit Not Found\"}");
        assertEquals(Optional.of(false), source.isAncestor(repo, PRIOR, HEAD));
    }
}
