package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.ForgeBodyLimit;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A GitLab note fits GitLab's limit (artyomsv/code-spire#529), against a WireMock GitLab. */
class GitLabBodyLimitTest {

    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");
    private static final String NOTES = "/projects/sandbox%2Fdemo-repo/merge_requests/42/notes";
    private static final String FIRST = "### Code Spire review (`TEST`)";

    private final ObjectMapper mapper = new ObjectMapper();
    private WireMockServer server;
    private GitLabCommentSink sink;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        sink = new GitLabCommentSink(new GitLabClient(
                new GitLabConfig("http://localhost:" + server.port(), "test-token"), mapper));
        server.stubFor(post(urlEqualTo(NOTES)).willReturn(okJson("{\"id\":991}")));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private String sentBody() throws Exception {
        return mapper.readTree(server.findAll(postRequestedFor(urlEqualTo(NOTES))).get(0).getBodyAsString())
                .path("body").asText();
    }

    @Test
    void aSummaryOverTheLimitIsCutAndKeepsItsFirstLine() throws Exception {
        sink.postSummary(REPO, 42, FIRST + "\n\n" + "TEST line of a long summary\n".repeat(40_000));
        String body = sentBody();
        assertTrue(ForgeBodyLimit.bytes(body) <= GitLabCommentSink.BODY_LIMIT, "bytes " + ForgeBodyLimit.bytes(body));
        assertTrue(body.startsWith(FIRST + "\n"));
        assertTrue(body.contains("was cut to fit the forge's size limit"));
    }

    @Test
    void theLimitStaysUnderWhatGitLabDocuments() {
        assertTrue(GitLabCommentSink.BODY_LIMIT < 1_000_000);
    }

    @Test
    void aShortSummaryIsSentAsItIs() throws Exception {
        sink.postSummary(REPO, 42, "**Summary**");
        assertEquals("**Summary**", sentBody());
    }
}
