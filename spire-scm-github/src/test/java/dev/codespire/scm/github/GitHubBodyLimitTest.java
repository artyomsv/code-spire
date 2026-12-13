package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.ForgeBodyLimit;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.Side;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every body GitHub receives fits its limit (artyomsv/code-spire#529), against a WireMock GitHub. */
class GitHubBodyLimitTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String REVIEWS = "/repos/TEST-owner/TEST-repo/pulls/42/reviews";
    private static final String ISSUE_COMMENTS = "/repos/TEST-owner/TEST-repo/issues/42/comments";
    private static final String HEAD = "b".repeat(40);
    private static final String FIRST = "### Code Spire review (`" + HEAD + "`) <!-- code-spire-run:TEST -->";
    private static final String LONG = FIRST + "\n\n" + "TEST line of a long summary\n".repeat(3_000);

    private final ObjectMapper mapper = new ObjectMapper();
    private WireMockServer server;
    private GitHubCommentSink sink;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        sink = new GitHubCommentSink(new GitHubClient(
                new GitHubConfig(server.baseUrl(), "TEST-token-do-not-print", "unused"), mapper), "TEST-bot");
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private JsonNode sent(String path) throws Exception {
        return mapper.readTree(server.findAll(postRequestedFor(urlEqualTo(path))).get(0).getBodyAsString());
    }

    @Test
    void aReviewBodyAndItsInlineBodiesAreCutToTheLimitAndKeepTheirFirstLine() throws Exception {
        server.stubFor(post(urlEqualTo(REVIEWS)).willReturn(okJson("{\"id\":501,\"state\":\"COMMENTED\"}")));
        server.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/pulls/42/comments?per_page=100&page=1"))
                .willReturn(okJson("[{\"pull_request_review_id\":501,\"id\":9001,\"path\":\"src/A.java\","
                        + "\"line\":12,\"side\":\"RIGHT\",\"start_line\":null}]")));
        InlineComment inline = new InlineComment(new InlineAnchor("src/A.java", "src/A.java", null, 12, Side.NEW), LONG);

        sink.postReview(REPO, 42, HEAD, new ReviewSubmission(ReviewVerdict.COMMENT, LONG, List.of(inline)));

        JsonNode review = sent(REVIEWS);
        for (String body : List.of(review.path("body").asText(), review.path("comments").get(0).path("body").asText())) {
            assertTrue(ForgeBodyLimit.bytes(body) <= GitHubReviewApi.BODY_LIMIT, "bytes " + ForgeBodyLimit.bytes(body));
            assertTrue(body.startsWith(FIRST + "\n"), "the run marker line is kept");
            assertTrue(body.contains("was cut to fit the forge's size limit"));
        }
    }

    @Test
    void theLimitStaysUnderWhatGitHubRefuses() {
        assertTrue(GitHubReviewApi.BODY_LIMIT < 65_536);
    }

    @Test
    void aSummaryOverTheLimitIsCutAndAShortOneIsSentAsItIs() throws Exception {
        server.stubFor(post(urlEqualTo(ISSUE_COMMENTS)).willReturn(okJson("{\"id\":991}")));

        sink.postSummary(REPO, 42, LONG);
        String body = sent(ISSUE_COMMENTS).path("body").asText();
        assertTrue(ForgeBodyLimit.bytes(body) <= GitHubReviewApi.BODY_LIMIT);
        assertTrue(body.startsWith(FIRST));

        server.resetRequests();
        sink.postSummary(REPO, 42, "**Summary**");
        assertEquals("**Summary**", sent(ISSUE_COMMENTS).path("body").asText());
    }
}
