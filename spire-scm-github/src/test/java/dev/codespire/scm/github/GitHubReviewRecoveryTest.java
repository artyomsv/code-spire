package dev.codespire.scm.github;

import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubReviewRecoveryTest extends GitHubReviewFixture {
    @Test
    void matchingMarkerWithoutCoordinatesDoesNotProveAbsence() {
        stubComments(511, """
                [{"id":2,"path":"a","line":null,"side":"RIGHT","original_commit_id":"%s","body":"mark","user":{"login":"TEST-bot"}}]
                """.formatted(HEAD));
        assertThrows(CommentSink.LookupIncomplete.class,
                () -> sink.findInline(REPO, 42, HEAD, single("a", 4).anchor(), "mark"));
    }

    @Test
    void fullTwentiethPageCanCompleteTheReview() {
        stubCreated(501);
        for (int page = 1; page <= 20; page++) {
            String row = page < 20 ? "{}" : """
                    {"id":42,"pull_request_review_id":501,"path":"a","side":"RIGHT","line":4}
                    """;
            String json = "[" + String.join(",", java.util.Collections.nCopies(100, row)) + "]";
            server.stubFor(get(urlEqualTo(PR_COMMENTS + "?per_page=100&page=" + page)).willReturn(okJson(json)));
        }
        ReviewSubmission review = new ReviewSubmission(ReviewVerdict.COMMENT, BODY, List.of(single("a", 4)));
        assertEquals("42", sink.postReview(REPO, 42, HEAD, review).orElseThrow().inlineThreads().get("a:4:NEW"));
    }

    @Test
    void exactPartHeaderAcceptsTheOldPrimaryButNeverAPrefixOrAnotherPart() {
        String run = HEADER + " <!-- code-spire-run:one -->";
        String part = run + " <!-- code-spire-part:1 -->";
        stubReviews("""
                [{"id":1,"state":"APPROVED","commit_id":"%s","body":"%s\\nold","user":{"login":"TEST-bot"}},
                 {"id":2,"state":"COMMENTED","commit_id":"%s","body":"%s extra","user":{"login":"TEST-bot"}},
                 {"id":3,"state":"COMMENTED","commit_id":"%s","body":"%s <!-- code-spire-part:2 -->","user":{"login":"TEST-bot"}}]
                """.formatted(HEAD, run, HEAD, part, HEAD, run));
        assertEquals("1", sink.findReview(REPO, 42, HEAD,
                new ReviewSubmission(ReviewVerdict.APPROVE, part, List.of())).orElseThrow().reviewRef());
        assertTrue(sink.findReview(REPO, 42, HEAD, new ReviewSubmission(ReviewVerdict.APPROVE, BODY, List.of())).isEmpty());
    }

    @Test
    void aFailedReadBackRetainsAcceptanceAndFindRecoversOnlyItsOwnThread() {
        stubCreated(510);
        server.stubFor(get(urlEqualTo(PR_COMMENTS + "?per_page=100&page=1")).willReturn(aResponse().withStatus(503)));
        ReviewSubmission review = new ReviewSubmission(ReviewVerdict.APPROVE, BODY, List.of(single("a", 4)));
        PostedReview accepted = assertThrows(CommentSink.ReviewThreadsUnread.class,
                () -> sink.postReview(REPO, 42, HEAD, review)).review();
        assertEquals("510", accepted.reviewRef());
        assertTrue(accepted.inlineThreads().isEmpty());
        stubReviews("""
                [{"id":510,"state":"APPROVED","commit_id":"%s","body":"%s","user":{"login":"TEST-bot"}}]
                """.formatted(HEAD, HEADER));
        assertEquals("510", assertThrows(CommentSink.ReviewThreadsUnread.class,
                () -> sink.findReview(REPO, 42, HEAD, review)).review().reviewRef());
        stubComments(510, """
                [{"id":90,"path":"a","line":4,"side":"RIGHT","in_reply_to_id":91},
                 {"id":91,"path":"a","line":4,"side":"RIGHT"}]
                """);
        assertEquals(Map.of("a:4:NEW", "91"), sink.findReview(REPO, 42, HEAD, review).orElseThrow().inlineThreads());
        server.verify(1, postRequestedFor(urlEqualTo(REVIEWS)));
    }

    @Test
    void incompleteLookupCannotAuthorizeAWrite() {
        stubReviews("{}");
        assertThrows(java.io.UncheckedIOException.class, () -> sink.findReview(REPO, 42, HEAD,
                new ReviewSubmission(ReviewVerdict.COMMENT, BODY, List.of())));
    }

    @Test
    void separateFallbackLookupRequiresBotHeadMarkerAndAnchor() {
        stubComments(511, """
                [{"id":1,"path":"a","line":4,"side":"RIGHT","original_commit_id":"%s","body":"mark extra","user":{"login":"TEST-bot"}},
                 {"id":2,"path":"a","line":4,"side":"RIGHT","original_commit_id":"%s","body":"mark\\ntext","user":{"login":"TEST-bot"}}]
                """.formatted(HEAD, HEAD));
        assertEquals(Optional.of("2"), sink.findInline(REPO, 42, HEAD, single("a", 4).anchor(), "mark"));
        assertTrue(sink.findInline(REPO, 42, OLD_HEAD, single("a", 4).anchor(), "mark").isEmpty());
    }

}
