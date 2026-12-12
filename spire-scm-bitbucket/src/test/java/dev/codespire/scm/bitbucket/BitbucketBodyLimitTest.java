package dev.codespire.scm.bitbucket;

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

/** A Bitbucket Cloud comment fits the limit used for it (artyomsv/code-spire#529), against a WireMock Bitbucket. */
class BitbucketBodyLimitTest {

    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");
    private static final String COMMENTS = "/repositories/sandbox/demo-repo/pullrequests/42/comments";
    private static final String FIRST = "### Code Spire review (`TEST`)";

    private final ObjectMapper mapper = new ObjectMapper();
    private WireMockServer server;
    private BitbucketCloudCommentSink sink;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        sink = new BitbucketCloudCommentSink(new BitbucketCloudClient(new BitbucketCloudConfig(
                "http://localhost:" + server.port(), "test-bot", "test-app-password", "test-secret"), mapper));
        server.stubFor(post(urlEqualTo(COMMENTS)).willReturn(okJson("{\"id\":991}")));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private String sentBody() throws Exception {
        return mapper.readTree(server.findAll(postRequestedFor(urlEqualTo(COMMENTS))).get(0).getBodyAsString())
                .path("content").path("raw").asText();
    }

    @Test
    void aSummaryOverTheLimitIsCutAndKeepsItsFirstLine() throws Exception {
        sink.postSummary(REPO, 42, FIRST + "\n\n" + "TEST line of a long summary\n".repeat(2_000));
        String body = sentBody();
        assertTrue(ForgeBodyLimit.bytes(body) <= BitbucketCloudCommentSink.BODY_LIMIT, "bytes " + ForgeBodyLimit.bytes(body));
        assertTrue(body.startsWith(FIRST + "\n"));
        assertTrue(body.contains("was cut to fit the forge's size limit"));
    }

    @Test
    void theLimitStaysUnderBitbucketServersMeasuredOne() {
        assertTrue(BitbucketCloudCommentSink.BODY_LIMIT < 32_768);
    }

    @Test
    void aShortSummaryIsSentAsItIs() throws Exception {
        sink.postSummary(REPO, 42, "**Summary**");
        assertEquals("**Summary**", sentBody());
    }
}
