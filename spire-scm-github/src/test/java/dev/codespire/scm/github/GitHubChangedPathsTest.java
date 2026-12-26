package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Which files a base branch's move changes (artyomsv/code-spire#754). A short list must never look whole. */
class GitHubChangedPathsTest {
    private static final String BASE = "1".repeat(40);
    private static final String HEAD = "2".repeat(40);
    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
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

    private void compareAnswers(int status, String body) {
        api.stubFor(get(urlPathEqualTo("/repos/TEST-owner/TEST-repo/compare/" + BASE + "..." + HEAD))
                .willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
    }

    private void compareAnswersFiles(int count) {
        compareAnswers(200, IntStream.range(0, count).mapToObj(file -> "{\"filename\":\"TEST-file-" + file + "\"}")
                .collect(Collectors.joining(",", "{\"files\":[", "]}")));
    }

    @Test
    void aRenameGivesBothNames() {
        compareAnswers(200, """
                {"files":[{"filename":"src/New.java","previous_filename":"src/Old.java","status":"renamed"},
                          {"filename":"README.md","status":"modified"}]}
                """);
        assertEquals(Optional.of(Set.of("src/New.java", "src/Old.java", "README.md")), source.fetchChangedPaths(repo, BASE, HEAD));
    }

    @Test
    void aListAtGitHubsCapIsNotWhole() {
        compareAnswersFiles(300);
        assertEquals(Optional.empty(), source.fetchChangedPaths(repo, BASE, HEAD));
    }

    @Test
    void aListBelowTheCapIsWhole() {
        compareAnswersFiles(299);
        assertEquals(299, source.fetchChangedPaths(repo, BASE, HEAD).orElseThrow().size());
    }

    @Test
    void noFilesInTheAnswerIsNotNoChange() {
        compareAnswers(200, "{\"status\":\"ahead\"}");
        assertEquals(Optional.empty(), source.fetchChangedPaths(repo, BASE, HEAD));
        compareAnswers(200, "{\"status\":\"identical\",\"files\":[]}");
        assertEquals(Optional.of(Set.of()), source.fetchChangedPaths(repo, BASE, HEAD));
    }

    @Test
    void aFailedReadThrows() {
        compareAnswers(404, "{\"message\":\"Not Found\"}");
        assertThrows(GitHubApiException.class, () -> source.fetchChangedPaths(repo, BASE, HEAD));
    }
}
