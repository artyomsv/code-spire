package dev.codespire.scm.bitbucket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Listing {@code .codespire.d/} on the target branch (review quality increment 4a). */
class BitbucketRuleFolderTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String URL = "/repositories/TEST-owner/TEST-repo/src/main/.codespire.d/?pagelen=100&page=";

    private WireMockServer server;
    private BitbucketCloudDiffSource source;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        source = new BitbucketCloudDiffSource(new BitbucketCloudClient(new BitbucketCloudConfig(
                "http://localhost:" + server.port(), "test-bot", "test-app-password", "test-secret"),
                new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void listsTheFilesOnEveryPageAndLeavesFoldersOut() {
        stub(1, 200, """
                {"values":[{"type":"commit_file","path":".codespire.d/java.md"},
                           {"type":"commit_directory","path":".codespire.d/nested"}],
                 "next":"http://localhost/repositories/TEST-owner/TEST-repo/src/main/.codespire.d/?page=2"}""");
        stub(2, 200, """
                {"values":[{"type":"commit_file","path":".codespire.d/tests.md"}]}""");

        assertEquals(List.of(".codespire.d/java.md", ".codespire.d/tests.md"),
                source.listFilesOnBranch(REPO, "main", ".codespire.d"));
    }

    @Test
    void noFolderIsNoFiles() {
        stub(1, 404, "{\"type\":\"error\",\"error\":{\"message\":\"No such file or directory\"}}");
        assertEquals(List.of(), source.listFilesOnBranch(REPO, "main", ".codespire.d"));
    }

    /** A listed rule file's name is path data: a space, {@code ?} or {@code #} in it never reaches the query. */
    @Test
    void aHostileFileNameIsReadAsAPath() {
        server.stubFor(get(urlEqualTo("/repositories/TEST-owner/TEST-repo/src/main/.codespire.d/Java%20Style%3Fx%23.md"))
                .willReturn(aResponse().withStatus(200).withBody("TEST rules")));

        assertEquals("TEST rules", source.fetchTextFileOnBranch(REPO, "main", ".codespire.d/Java Style?x#.md"));
    }

    private void stub(int page, int status, String body) {
        server.stubFor(get(urlEqualTo(URL + page)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }
}
