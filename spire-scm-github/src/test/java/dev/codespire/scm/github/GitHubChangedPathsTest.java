package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Map;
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
        compareAnswers(200, IntStream.range(0, count).mapToObj(file -> "{\"filename\":\"TEST-file-" + file + "\",\"sha\":\"TEST-blob\"}")
                .collect(Collectors.joining(",", "{\"files\":[", "]}")));
    }

    @Test
    void eachPathHasItsContentAndARenameBothNames() {
        compareAnswers(200, """
                {"files":[{"filename":"src/New.java","previous_filename":"src/Old.java","status":"renamed","sha":"TEST-new"},
                          {"filename":"README.md","status":"modified","sha":"TEST-readme"},
                          {"filename":"Gone.md","status":"removed","sha":"TEST-was"}]}
                """);
        assertEquals(Optional.of(Map.of("src/New.java", "TEST-new", "src/Old.java", "", "README.md", "TEST-readme", "Gone.md", "")), source.fetchChangedFiles(repo, BASE, HEAD));
    }

    /** Without it two sides cannot be compared, and "the same" would be a guess. */
    @Test
    void aFileWithoutItsContentIdIsNotAWholeAnswer() {
        compareAnswers(200, "{\"files\":[{\"filename\":\"README.md\",\"status\":\"modified\"}]}");
        assertEquals(Optional.empty(), source.fetchChangedFiles(repo, BASE, HEAD));
    }

    @Test
    void aListAtGitHubsCapIsNotWhole() {
        compareAnswersFiles(300);
        assertEquals(Optional.empty(), source.fetchChangedFiles(repo, BASE, HEAD));
    }

    @Test
    void aListBelowTheCapIsWhole() {
        compareAnswersFiles(299);
        assertEquals(299, source.fetchChangedFiles(repo, BASE, HEAD).orElseThrow().size());
    }

    @Test
    void noFilesInTheAnswerIsNotNoChange() {
        compareAnswers(200, "{\"status\":\"ahead\"}");
        assertEquals(Optional.empty(), source.fetchChangedFiles(repo, BASE, HEAD));
        compareAnswers(200, "{\"status\":\"identical\",\"files\":[]}");
        assertEquals(Optional.of(Map.of()), source.fetchChangedFiles(repo, BASE, HEAD));
    }

    @Test
    void aFailedReadThrows() {
        compareAnswers(404, "{\"message\":\"Not Found\"}");
        assertThrows(GitHubApiException.class, () -> source.fetchChangedFiles(repo, BASE, HEAD));
    }
}
