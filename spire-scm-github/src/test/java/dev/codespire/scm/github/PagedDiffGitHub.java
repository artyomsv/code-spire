package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.RepoRef;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

/**
 * A WireMock GitHub for the paged diff tests: one pull request whose one-call diff is refused, its
 * {@code changed_files} count and the pages of its file list.
 */
final class PagedDiffGitHub {

    static final String PR = "/repos/TEST-owner/TEST-repo/pulls/42";
    static final String FILES = PR + "/files";
    static final String DIFF_MEDIA = "application/vnd.github.diff";
    static final String JSON_MEDIA = "application/vnd.github+json";
    static final String PATCH = "@@ -1,2 +1,2 @@\n keep\n-old\n+new";

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final ObjectMapper JSON = new ObjectMapper();

    final WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private final GitHubDiffSource diffSource;

    PagedDiffGitHub() {
        server.start();
        diffSource = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig("http://localhost:" + server.port(), "test-token", "test-secret"), JSON));
    }

    void stop() {
        server.stop();
    }

    void reset() {
        server.resetAll();
    }

    Diff fetchDiff(String commit) {
        return diffSource.fetchDiff(REPO, 42, commit);
    }

    /** The 406 this adapter already treats as "GitHub will not make this diff". */
    void refuseTheOneCallDiff() {
        server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(DIFF_MEDIA))
                .willReturn(aResponse().withStatus(406)));
    }

    void pullRequestChanges(int changedFiles) {
        server.stubFor(get(urlEqualTo(PR)).withHeader("Accept", equalTo(JSON_MEDIA))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody("{\"number\":42,\"changed_files\":" + changedFiles + "}")));
    }

    void page(int number, ArrayNode entries) {
        server.stubFor(get(urlEqualTo(FILES + "?per_page=100&page=" + number))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody(entries.toString())));
    }

    static ArrayNode noFiles() {
        return JSON.createArrayNode();
    }

    /** {@code count} modified files, {@code src/File<from>.java} onwards, each with {@link #PATCH}. */
    static ArrayNode modifiedFiles(int from, int count) {
        ArrayNode files = noFiles();
        for (int i = from; i < from + count; i++) {
            files.add(file("src/File" + i + ".java", "modified", 2, PATCH));
        }
        return files;
    }

    /** One entry of the file list; a null patch is a patch GitHub left out. */
    static ObjectNode file(String path, String status, int changes, String patch) {
        ObjectNode entry = JSON.createObjectNode().put("filename", path).put("status", status)
                .put("changes", changes);
        if (patch != null) {
            entry.put("patch", patch);
        }
        return entry;
    }
}
