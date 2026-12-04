package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Listing {@code .codespire.d/} on the target branch (review quality increment 4a). */
class GitLabRuleFolderTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String URL = "/projects/TEST-owner%2FTEST-repo/repository/tree?path=.codespire.d"
            + "&ref=TEST%2Fmain&per_page=100&page=";

    private WireMockServer server;
    private GitLabDiffSource source;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        source = new GitLabDiffSource(new GitLabClient(new GitLabConfig(server.baseUrl(), "test-token"),
                new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void listsTheBlobsAndLeavesFoldersAndSubmodulesOut() {
        stub(1, 200, """
                [{"name":"java.md","path":".codespire.d/java.md","type":"blob"},
                 {"name":"nested","path":".codespire.d/nested","type":"tree"},
                 {"name":"lib","path":".codespire.d/lib","type":"commit"},
                 {"name":"tests.md","path":".codespire.d/tests.md","type":"blob"}]""");
        assertEquals(List.of(".codespire.d/java.md", ".codespire.d/tests.md"),
                source.listFilesOnBranch(REPO, "TEST/main", ".codespire.d"));
    }

    @Test
    void walksAFullPageToTheNext() {
        List<String> first = new ArrayList<>();
        StringBuilder page = new StringBuilder("[");
        for (int i = 0; i < 100; i++) {
            String path = ".codespire.d/TEST-" + i + ".md";
            first.add(path);
            page.append(i == 0 ? "" : ",").append("{\"path\":\"").append(path).append("\",\"type\":\"blob\"}");
        }
        stub(1, 200, page.append(']').toString());
        stub(2, 200, "[{\"path\":\".codespire.d/zz.md\",\"type\":\"blob\"}]");

        List<String> files = source.listFilesOnBranch(REPO, "TEST/main", ".codespire.d");

        assertEquals(101, files.size());
        assertEquals(first, files.subList(0, 100));
        assertEquals(".codespire.d/zz.md", files.get(100));
    }

    @Test
    void noFolderIsNoFiles() {
        stub(1, 404, "{\"message\":\"404 Tree Not Found\"}");
        assertEquals(List.of(), source.listFilesOnBranch(REPO, "TEST/main", ".codespire.d"));
    }

    /**
     * GitLab reads the file path as a path parameter: percent-decoded, a {@code +} kept as {@code +}. A space must go
     * as %20, or {@code Java Style.md} is looked up as {@code Java+Style.md} and silently not found.
     */
    @Test
    void aFileNameWithASpaceOrAPlusIsReadUnderItsOwnName() {
        server.stubFor(get(urlEqualTo("/projects/TEST-owner%2FTEST-repo/repository/files/.codespire.d%2FJava%20Style"
                + "%2Bmore%3F%23.md/raw?ref=TEST%2Fmain")).willReturn(aResponse().withStatus(200).withBody("TEST rules")));

        assertEquals("TEST rules", source.fetchTextFileOnBranch(REPO, "TEST/main", ".codespire.d/Java Style+more?#.md"));
    }

    private void stub(int page, int status, String body) {
        server.stubFor(get(urlEqualTo(URL + page)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }
}
