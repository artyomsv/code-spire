package dev.codespire.scm.github;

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
class GitHubRuleFolderTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String URL = "/repos/TEST-owner/TEST-repo/contents/.codespire.d?ref=TEST%2Fmain";

    private WireMockServer server;
    private GitHubDiffSource source;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        source = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig("http://localhost:" + server.port(), "test-token", "test-secret"), new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void listsTheFilesAndLeavesFoldersOut() {
        stub(200, """
                [{"name":"java.md","path":".codespire.d/java.md","type":"file"},
                 {"name":"nested","path":".codespire.d/nested","type":"dir"},
                 {"name":"tests.md","path":".codespire.d/tests.md","type":"file"}]""");
        assertEquals(List.of(".codespire.d/java.md", ".codespire.d/tests.md"),
                source.listFilesOnBranch(REPO, "TEST/main", ".codespire.d"));
    }

    @Test
    void noFolderIsNoFiles() {
        stub(404, "{\"message\":\"Not Found\"}");
        assertEquals(List.of(), source.listFilesOnBranch(REPO, "TEST/main", ".codespire.d"));
    }

    @Test
    void aFileWhereTheFolderShouldBeIsNoFiles() {
        stub(200, "{\"name\":\".codespire.d\",\"path\":\".codespire.d\",\"type\":\"file\"}");
        assertEquals(List.of(), source.listFilesOnBranch(REPO, "TEST/main", ".codespire.d"));
    }

    /**
     * A listed rule file's name is the target tree's own text. Unencoded, a name carrying {@code ?ref=} would read
     * another branch; encoded, it is only a path, and the target branch is the one ref sent.
     */
    @Test
    void aHostileFileNameIsReadAsAPathOnTheTargetBranchOnly() {
        server.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/contents/.codespire.d/a%20b%3Fref%3DTEST-feature%26x"
                + "%3D%25%23.md?ref=TEST%2Fmain")).willReturn(aResponse().withStatus(200).withBody("TEST base rules")));

        assertEquals("TEST base rules", source.fetchTextFileOnBranch(REPO, "TEST/main",
                ".codespire.d/a b?ref=TEST-feature&x=%#.md"));
    }

    private void stub(int status, String body) {
        server.stubFor(get(urlEqualTo(URL)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }
}
