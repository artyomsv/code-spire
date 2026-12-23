package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The workflow files of one commit, which say whether a check's name is the repository's own text. */
class GitHubWorkflowFilesTest {

    private static final String HEAD = "b".repeat(40);
    private WireMockServer api;
    private GitHubDiffSource source;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        source = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private List<String> read(String answer) {
        api.stubFor(post(urlEqualTo("/graphql"))
                .withRequestBody(matchingJsonPath("$.variables.folder", equalTo(HEAD + ":.github/workflows")))
                .willReturn(okJson(answer)));
        return source.fetchCiDefinitions(new RepoRef("TEST-owner", "TEST-repo"), HEAD);
    }

    @Test
    void everyFileWithATextIsRead() {
        assertEquals(List.of("TEST-a", "TEST-b"), read("{\"data\":{\"repository\":{\"object\":{\"entries\":["
                + "{\"object\":{\"text\":\"TEST-a\"}},{\"object\":{\"text\":null}},{\"object\":{}},"
                + "{\"object\":{\"text\":\"TEST-b\"}}]}}}}"));
    }

    @Test
    void aCommitWithoutWorkflowsHasNoFiles() {
        assertEquals(List.of(), read("{\"data\":{\"repository\":{\"object\":null}}}"));
    }

    @Test
    void aRefusedReadFails() {
        assertThrows(GitHubApiException.class, () -> read("{\"errors\":[{\"type\":\"FORBIDDEN\"}]}"));
    }
}
