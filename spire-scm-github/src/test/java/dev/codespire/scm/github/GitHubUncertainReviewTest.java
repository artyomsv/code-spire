package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.Side;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Collections;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A review whose post or threads GitHub does not confirm (artyomsv/code-spire#727), against a WireMock GitHub. */
class GitHubUncertainReviewTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String PULL = "/repos/TEST-owner/TEST-repo/pulls/42";
    private static final String REVIEWS = PULL + "/reviews";
    private static final String REVIEWS_PAGE_1 = REVIEWS + "?per_page=100&page=1";
    private static final String COMMENTS_PAGE_1 = PULL + "/comments?per_page=100&page=1";
    private static final String HEAD = "b".repeat(40);
    private static final String BODY = "### Code Spire review (`" + HEAD + "`)\n\nTEST summary\n";
    private static final ReviewSubmission BODY_ONLY = new ReviewSubmission(ReviewVerdict.APPROVE, BODY, List.of());
    private static final ReviewSubmission WITH_COMMENT = new ReviewSubmission(ReviewVerdict.APPROVE, BODY, List.of(
            new InlineComment(new InlineAnchor("src/A.java", "src/A.java", null, 12, Side.NEW), "TEST comment")));

    private WireMockServer server;
    private GitHubClient client;
    private GitHubCommentSink sink;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        client = new GitHubClient(new GitHubConfig(server.baseUrl(), "TEST-token-do-not-print", "unused"), new ObjectMapper());
        sink = new GitHubCommentSink(client, "TEST-bot");
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private void stubOwnReview(int id) {
        server.stubFor(get(urlEqualTo(REVIEWS_PAGE_1)).willReturn(okJson("""
                [ {"id":%d,"state":"CHANGES_REQUESTED","commit_id":"%s","body":"### Code Spire review (`%s`)","user":{"login":"TEST-bot"}} ]
                """.formatted(id, HEAD, HEAD))));
    }

    /** GitHub saves every inline comment before it answers, so the post has its own limit. */
    @Test
    void thePostOfAReviewMayTakeLongerThanARead() {
        GitHubCommentSink hurried = new GitHubCommentSink(client.withRequestLimit(Duration.ofSeconds(1)), "TEST-bot");
        server.stubFor(post(urlEqualTo(REVIEWS)).willReturn(okJson("{\"id\":507}").withFixedDelay(2_500)));
        server.stubFor(get(urlEqualTo(REVIEWS_PAGE_1)).willReturn(okJson("[]").withFixedDelay(2_500)));

        assertEquals("507", hurried.postReview(REPO, 42, HEAD, BODY_ONLY).orElseThrow().reviewRef());
        assertThrows(UncheckedIOException.class, () -> hurried.findReview(REPO, 42, HEAD, BODY_ONLY),
                "a read keeps the short limit");
    }

    /** Each page is within its own limit, but together they are not: the pages of one look share the time. */
    @Test
    void thePagesOfOneLookShareOneLimit() {
        String fullPage = "[" + String.join(",", Collections.nCopies(100, "{\"id\":1}")) + "]";
        for (int page = 1; page <= 3; page++) {
            server.stubFor(get(urlEqualTo(REVIEWS + "?per_page=100&page=" + page))
                    .willReturn(okJson(page < 3 ? fullPage : "[]").withFixedDelay(700)));
        }
        GitHubReviewReads reads = new GitHubReviewReads(client, PULL, Duration.ofSeconds(1));
        assertThrows(UncheckedIOException.class, reads::reviews);
        server.verify(0, getRequestedFor(urlEqualTo(REVIEWS + "?per_page=100&page=3")));
    }

    /** A request's own limit starts again at each redirect, so the whole page read needs one. */
    @Test
    void theRedirectOfAPageSharesItsLimit() {
        server.stubFor(get(urlEqualTo(REVIEWS_PAGE_1)).willReturn(aResponse().withStatus(302)
                .withHeader("Location", server.baseUrl() + "/TEST-moved").withFixedDelay(700)));
        server.stubFor(get(urlEqualTo("/TEST-moved")).willReturn(okJson("[]").withFixedDelay(700)));
        GitHubReviewReads reads = new GitHubReviewReads(client, PULL, Duration.ofSeconds(1));
        assertThrows(UncheckedIOException.class, reads::reviews);
    }

    /** A request's own limit ends when the headers arrive; a body that comes slowly must not outlive the look. */
    @Test
    void theBodyOfAPageSharesItsLimit() {
        server.stubFor(get(urlEqualTo(REVIEWS_PAGE_1)).willReturn(okJson("[{\"id\":1}]").withChunkedDribbleDelay(4, 3_000)));
        GitHubReviewReads reads = new GitHubReviewReads(client, PULL, Duration.ofSeconds(1));
        assertThrows(UncheckedIOException.class, reads::reviews);
    }

    /** A proxy's notice with HTTP 200 is not an empty list: read as one, it would post a second review. */
    @Test
    void anAnswerThatIsNoListIsNotReadAsNoReview() {
        for (String answer : List.of("{\"message\":\"TEST maintenance\"}", "null", "")) {
            server.stubFor(get(urlEqualTo(REVIEWS_PAGE_1)).willReturn(okJson(answer)));
            assertThrows(UncheckedIOException.class, () -> sink.findReview(REPO, 42, HEAD, BODY_ONLY), answer);
        }
    }

    /** Another host's login would search for the wrong bot, miss the saved review and post a second one. */
    @Test
    void theLoginIsNotTakenFromAnotherHost() {
        WireMockServer other = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        other.start();
        try {
            other.stubFor(get(urlEqualTo("/user")).willReturn(okJson("{\"login\":\"TEST-other\"}")));
            server.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(302)
                    .withHeader("Location", other.baseUrl() + "/user")));
            stubOwnReview(511);
            assertThrows(GitHubApiException.class, () -> new GitHubCommentSink(client).findReview(REPO, 42, HEAD, BODY_ONLY));
            other.verify(0, getRequestedFor(urlEqualTo("/user")));
        } finally {
            other.stop();
        }
    }

    /** Nor are the reviews and their comments: another host's empty list would read as "no review" and post a second one. */
    @Test
    void theReviewsAndCommentsAreNotTakenFromAnotherHost() {
        WireMockServer other = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        other.start();
        try {
            other.stubFor(get(urlEqualTo("/TEST-moved")).willReturn(okJson("[]")));
            server.stubFor(get(urlEqualTo(REVIEWS_PAGE_1)).willReturn(aResponse().withStatus(302)
                    .withHeader("Location", other.baseUrl() + "/TEST-moved")));
            server.stubFor(get(urlEqualTo(COMMENTS_PAGE_1)).willReturn(aResponse().withStatus(302)
                    .withHeader("Location", other.baseUrl() + "/TEST-moved")));
            assertThrows(GitHubApiException.class, () -> sink.findReview(REPO, 42, HEAD, WITH_COMMENT));
            stubOwnReview(512);
            assertThrows(CommentSink.ReviewThreadsUnread.class, () -> sink.findReview(REPO, 42, HEAD, WITH_COMMENT));
            other.verify(0, getRequestedFor(urlEqualTo("/TEST-moved")));
        } finally {
            other.stop();
        }
    }

    /** GitHub gave the review its id, so a comment list that cannot be read must not lose it. */
    @Test
    void aCreatedReviewWhoseCommentsCannotBeReadIsKept() {
        server.stubFor(post(urlEqualTo(REVIEWS)).willReturn(okJson("{\"id\":508,\"html_url\":\"https://forge.example.test/508\"}")));
        server.stubFor(get(urlEqualTo(COMMENTS_PAGE_1)).willReturn(aResponse().withStatus(502)));
        CommentSink.ReviewThreadsUnread unread = assertThrows(CommentSink.ReviewThreadsUnread.class,
                () -> sink.postReview(REPO, 42, HEAD, WITH_COMMENT));
        assertEquals("508", unread.review().reviewRef());
        assertEquals(ReviewVerdict.APPROVE, unread.review().verdict());
        assertEquals("https://forge.example.test/508", unread.review().reviewUrl());
        assertEquals(502, assertInstanceOf(GitHubApiException.class, unread.getCause()).status(), "it decides a retry");
    }

    @Test
    void aFoundReviewWhoseCommentsCannotBeReadIsKept() {
        stubOwnReview(509);
        server.stubFor(get(urlEqualTo(COMMENTS_PAGE_1)).willReturn(aResponse().withStatus(503)));
        CommentSink.ReviewThreadsUnread unread = assertThrows(CommentSink.ReviewThreadsUnread.class,
                () -> sink.findReview(REPO, 42, HEAD, WITH_COMMENT));
        assertEquals("509", unread.review().reviewRef());
        assertEquals(ReviewVerdict.REQUEST_CHANGES, unread.review().verdict(), "what GitHub holds");
    }

    @Test
    void aBodyOnlyReviewIsFoundWithoutReadingComments() {
        stubOwnReview(510);
        server.stubFor(get(urlEqualTo(COMMENTS_PAGE_1)).willReturn(aResponse().withStatus(503)));
        assertEquals("510", sink.findReview(REPO, 42, HEAD, BODY_ONLY).orElseThrow().reviewRef());
        server.verify(0, getRequestedFor(urlEqualTo(COMMENTS_PAGE_1)));
    }

    /** A failed look-up of the login is a failed read: read as "no review", it would post a second one. */
    @Test
    void aFailedLoginLookUpIsNotReadAsNoReview() {
        server.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(503)));
        assertThrows(GitHubApiException.class, () -> new GitHubCommentSink(client).findReview(REPO, 42, HEAD, BODY_ONLY));
    }

    /** So is a success that names nobody, for example from a proxy. */
    @Test
    void anAnswerWithoutALoginIsNotReadAsNoReview() {
        for (String answer : List.of("{}", "{\"login\":\"\"}", "{\"login\":null}")) {
            server.stubFor(get(urlEqualTo("/user")).willReturn(okJson(answer)));
            assertThrows(UncheckedIOException.class,
                    () -> new GitHubCommentSink(client).findReview(REPO, 42, HEAD, BODY_ONLY), answer);
        }
    }

    /** A redirect can carry a signed link, so its body stays out of the failure. */
    @Test
    void aRedirectOfThePostIsRefusedWithoutItsBody() {
        server.stubFor(post(urlEqualTo(REVIEWS)).willReturn(aResponse().withStatus(302)
                .withHeader("Location", "https://sign-in.example.invalid/").withBody("TEST-signed-link")));
        GitHubApiException refused = assertThrows(GitHubApiException.class, () -> sink.postReview(REPO, 42, HEAD, BODY_ONLY));
        assertTrue(refused.getMessage().contains("redirect on POST refused"), refused.getMessage());
        assertFalse(refused.getMessage().contains("TEST-signed-link"));
    }
}
