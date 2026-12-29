package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.Side;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;


import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

abstract class GitHubReviewFixture {
    static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    static final String REVIEWS = "/repos/TEST-owner/TEST-repo/pulls/42/reviews";
    static final String HEAD = "b".repeat(40);
    static final String OLD_HEAD = "a".repeat(40);
    static final String HEADER = "### Code Spire review (`" + HEAD + "`)";
    static final String BODY = HEADER + "\n\nTEST summary\n";

    WireMockServer server;
    GitHubCommentSink sink;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        sink = new GitHubCommentSink(new GitHubClient(
                new GitHubConfig(server.baseUrl(), "TEST-token-do-not-print", "unused"), new ObjectMapper()), "TEST-bot");
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    static InlineComment single(String path, int newLine) {
        return new InlineComment(new InlineAnchor(path, path, null, newLine, Side.NEW), "TEST " + path);
    }

    static InlineComment ranged(String path, int start, int end) {
        return new InlineComment(new InlineAnchor(path, path, null, start, Side.NEW, end), "TEST range");
    }

    static InlineComment oldSide(String path, int oldLine) {
        return new InlineComment(new InlineAnchor(path, path, oldLine, null, Side.OLD), "TEST removed");
    }

    static String reviewLink(int id) {
        return "https://forge.example.test/TEST-owner/TEST-repo/pull/42#pullrequestreview-" + id;
    }

    void stubCreated(int id) {
        server.stubFor(post(urlEqualTo(REVIEWS)).willReturn(okJson(
                "{\"id\":" + id + ",\"state\":\"APPROVED\",\"html_url\":\"" + reviewLink(id) + "\"}")));
    }

    static final String PR_COMMENTS = "/repos/TEST-owner/TEST-repo/pulls/42/comments";

    /** The pull request's comment list, page 1, with every row belonging to review {@code id}. */
    void stubComments(int id, String json) {
        server.stubFor(get(urlEqualTo(PR_COMMENTS + "?per_page=100&page=1")).willReturn(okJson(ownedBy(id, json))));
    }

    static String ownedBy(int reviewId, String json) {
        return json.replace("{\"id\":", "{\"pull_request_review_id\":" + reviewId + ",\"id\":");
    }

    void stubReviews(String json) {
        server.stubFor(get(urlEqualTo(REVIEWS + "?per_page=100&page=1")).willReturn(okJson(json)));
    }

}
