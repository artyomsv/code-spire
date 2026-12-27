package dev.codespire.scm.bitbucket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.Side;
import dev.codespire.contract.scm.ThreadRef;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DiffSource + CommentSink against a WireMock Bitbucket (request shapes per SCM-MAPPING). */
class BitbucketCloudApiTest {

    @Test void readsTheExactEncodedBranchHeadForResume() {
        server.stubFor(get(urlEqualTo("/repositories/TEST-owner/TEST-repo/refs/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/branch\",\"target\":{\"hash\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}}")));
        assertEquals("b".repeat(40),diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }
    @Test void anotherBranchCannotSupplyTheResumeHead() {
        server.stubFor(get(urlEqualTo("/repositories/TEST-owner/TEST-repo/refs/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/other\",\"target\":{\"hash\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}}")));
        assertThrows(IllegalStateException.class,()->diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }
    @Test void malformedCommitCannotSupplyTheResumeHead() {
        server.stubFor(get(urlEqualTo("/repositories/TEST-owner/TEST-repo/refs/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/branch\",\"target\":{\"hash\":\"TEST-not-a-commit\"}}")));
        assertThrows(IllegalStateException.class,()->diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }

    private static WireMockServer server;
    private static BitbucketCloudDiffSource diffSource;
    private static BitbucketCloudCommentSink commentSink;
    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        BitbucketCloudClient client = new BitbucketCloudClient(
                new BitbucketCloudConfig("http://localhost:" + server.port(),
                        "test-bot", "test-app-password", "test-secret"),
                new ObjectMapper());
        diffSource = new BitbucketCloudDiffSource(client);
        commentSink = new BitbucketCloudCommentSink(client);
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    @BeforeEach
    void reset() {
        server.resetAll();
    }

    @Test
    void fetchesPullRequest() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "id": 42, "title": "Add feature", "state": "OPEN", "description": "desc",
                          "source": { "branch": {"name": "feature/x"}, "commit": {"hash": "abc123def456"} },
                          "destination": { "branch": {"name": "main"} },
                          "author": { "account_id": "author-1", "nickname": "jdoe", "display_name": "J. Doe" },
                          "links": { "html": {"href": "https://bitbucket.org/x"} } }
                        """)));

        PullRequest pr = diffSource.fetchPullRequest(REPO, 42);
        assertTrue(pr.openAt("abc123def456"));
        assertEquals("Add feature", pr.title());
        assertEquals("abc123def456", pr.headCommit());
        assertEquals("author-1", pr.author().providerUserId());
    }

    @Test
    void fetchesAndParsesDiff() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/diff"))
                .willReturn(aResponse().withHeader("Content-Type", "text/plain").withBody("""
                        diff --git a/src/App.java b/src/App.java
                        --- a/src/App.java
                        +++ b/src/App.java
                        @@ -1,2 +1,2 @@
                         keep
                        -old
                        +new
                        """)));

        Diff diff = diffSource.fetchDiff(REPO, 42, "abc123def456");
        assertEquals(1, diff.files().size());
        assertEquals("src/App.java", diff.files().getFirst().newPath());
        assertEquals("abc123def456", diff.headCommit());
    }

    @Test
    void notFoundDiffSurfacesAs404() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/diff"))
                .willReturn(aResponse().withStatus(404)));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "gone"));
        assertTrue(e.isNotFound()); // force-pushed-away commit -> treat as superseded
    }

    @Test
    void postsSummaryComment() {
        stubCommentCreated();
        CommentRef ref = commentSink.postSummary(REPO, 42, "**Summary**");
        assertEquals("991", ref.commentId());
        server.verify(postRequestedFor(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/comments"))
                .withRequestBody(equalToJson("""
                        { "content": { "raw": "**Summary**" } }
                        """)));
    }

    @Test
    void postsInlineCommentOnNewSideWithTo() {
        stubCommentCreated();
        commentSink.postInline(REPO, 42, "abc",
                new InlineAnchor("src/App.java", "src/App.java", null, 7, Side.NEW), "note");
        server.verify(postRequestedFor(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/comments"))
                .withRequestBody(equalToJson("""
                        { "content": { "raw": "note" }, "inline": { "path": "src/App.java", "to": 7 } }
                        """)));
    }

    @Test
    void postsInlineCommentOnOldSideWithFrom() {
        stubCommentCreated();
        commentSink.postInline(REPO, 42, "abc",
                new InlineAnchor("src/App.java", "src/App.java", 5, null, Side.OLD), "removed?");
        server.verify(postRequestedFor(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/comments"))
                .withRequestBody(equalToJson("""
                        { "content": { "raw": "removed?" }, "inline": { "path": "src/App.java", "from": 5 } }
                        """)));
    }

    @Test
    void replyUsesParentIdAndNoInline() {
        stubCommentCreated();
        commentSink.replyInThread(REPO, 42, new ThreadRef("77"), "answer");
        server.verify(postRequestedFor(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/comments"))
                .withRequestBody(equalToJson("""
                        { "content": { "raw": "answer" }, "parent": { "id": 77 } }
                        """)));
    }

    @Test
    void fetchesPullRequestAuthorWithoutEmail() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "id": 42,
                          "author": { "account_id": "author-9", "nickname": "jdoe", "display_name": "J. Doe" } }
                        """)));
        var author = commentSink.getPullRequestAuthor(REPO, 42);
        assertEquals("author-9", author.providerUserId());
        assertEquals("jdoe", author.username());
        org.junit.jupiter.api.Assertions.assertNull(author.email()); // never carried (SCM-MAPPING §1)
    }

    @Test
    void whoamiResolvesTheTokenOwner() {
        server.stubFor(get(urlEqualTo("/user"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "account_id": "712020:abc-def", "username": "spire_bot", "display_name": "Code Spire Bot" }
                        """)));
        var me = diffSource.whoami();
        assertEquals("712020:abc-def", me.providerUserId()); // the account_id -> bot account id
        assertEquals("spire_bot", me.username());
        assertEquals("Code Spire Bot", me.displayName());
    }

    @Test
    void whoamiOnBadTokenSurfacesAs401() {
        server.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(401)));
        BitbucketApiException e = assertThrows(BitbucketApiException.class, () -> diffSource.whoami());
        assertEquals(401, e.status());
    }

    @Test
    void assertRepoAccessibleReturnsOnA200() {
        server.stubFor(get(urlEqualTo("/repositories/acme/widgets")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json").withBody("{ \"full_name\": \"acme/widgets\" }")));
        diffSource.assertRepoAccessible(new RepoRef("acme", "widgets"));
    }

    @Test
    void assertRepoAccessibleThrowsNotFoundOn404() {
        server.stubFor(get(urlEqualTo("/repositories/acme/ghost")).willReturn(aResponse().withStatus(404)));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> diffSource.assertRepoAccessible(new RepoRef("acme", "ghost")));
        assertTrue(e.isNotFound());
    }

    // --- redirect + error handling (security review L5/L7) ---

    @Test
    void followsSameHostRedirectOnGet() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/diff"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "/moved-diff")));
        server.stubFor(get(urlEqualTo("/moved-diff"))
                .willReturn(aResponse().withHeader("Content-Type", "text/plain").withBody("""
                        diff --git a/src/App.java b/src/App.java
                        --- a/src/App.java
                        +++ b/src/App.java
                        @@ -1 +1 @@
                        -old
                        +new
                        """)));
        Diff diff = diffSource.fetchDiff(REPO, 42, "abc123def456");
        assertEquals(1, diff.files().size());
    }

    /**
     * {@code URI#resolve} throws an unchecked IllegalArgumentException on this Location. Unclassified,
     * it escapes every caller's ScmApiException handling — no retry decision, no 404/401 degradation —
     * and surfaces as an unhandled failure instead of one the pipeline knows how to absorb.
     */
    @Test
    void refusesAnUnparseableRedirectTarget() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/diff"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "http://")));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123def456"));
        assertTrue(e.getMessage().contains("unparseable redirect target refused"));
    }

    @Test
    void crossHostRedirectToLoopbackIsRefused() {
        // 127.0.0.1 differs from the configured base host (localhost) -> SSRF guard applies
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/diff"))
                .willReturn(aResponse().withStatus(302)
                        .withHeader("Location", "http://127.0.0.1:" + server.port() + "/loop")));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123def456"));
        assertTrue(e.getMessage().contains("non-public address refused"));
    }

    @Test
    void redirectOnPostIsRefused() {
        // replaying a POST against a Location could double-post the comment
        server.stubFor(post(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/comments"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "/elsewhere")));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> commentSink.postSummary(REPO, 42, "**Summary**"));
        assertEquals(302, e.status());
        assertTrue(e.getMessage().contains("redirect on POST refused"));
    }

    @Test
    void errorResponsesCarryATruncatedBodySnippet() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42"))
                .willReturn(aResponse().withStatus(400)
                        .withBody("{\"error\": {\"message\": \"bad anchor line\"}}")));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> diffSource.fetchPullRequest(REPO, 42));
        assertEquals(400, e.status());
        assertTrue(e.getMessage().contains("bad anchor line"));
    }

    @Test
    void rateLimitSurfacesAs429() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42"))
                .willReturn(aResponse().withStatus(429)));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> diffSource.fetchPullRequest(REPO, 42));
        assertTrue(e.isRateLimited());
    }

    @Test
    void rateLimitCarriesRetryAfter() {
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/7/diff"))
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "17").withBody("rate limited")));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> diffSource.fetchDiff(REPO, 7, "abc123"));
        assertEquals(429, e.status());
        assertTrue(e.isRateLimited());
        assertEquals(17, e.retryAfterSeconds());
    }

    @Test
    void aBranchHeadThatIsLimitedUntilADateCarriesIt() {
        String until = RFC_1123_DATE_TIME.format(Instant.now().plusSeconds(1200).atOffset(ZoneOffset.UTC));
        server.stubFor(get(urlEqualTo("/repositories/sandbox/demo-repo/refs/branches/main"))
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", until).withBody("rate limited")));
        BitbucketApiException e = assertThrows(BitbucketApiException.class, () -> diffSource.fetchBranchHead(REPO, "main"));
        assertTrue(e.isRateLimited());
        assertTrue(e.retryAfterSeconds() > 1100 && e.retryAfterSeconds() <= 1200, "waits " + e.retryAfterSeconds());
    }

    @Test
    void malformed2xxWithoutCommentIdIsRejected() {
        server.stubFor(post(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/comments"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{}")));
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> commentSink.postSummary(REPO, 42, "**Summary**"));
        assertTrue(e.getMessage().contains("no comment id"));
    }

    @Test
    void nonNumericThreadRefIsRejectedInsideTheAdapterContract() {
        BitbucketApiException e = assertThrows(BitbucketApiException.class,
                () -> commentSink.replyInThread(REPO, 42, new ThreadRef("not-a-number"), "answer"));
        assertTrue(e.getMessage().contains("not a numeric Bitbucket comment id"));
    }

    private void stubCommentCreated() {
        server.stubFor(post(urlEqualTo("/repositories/sandbox/demo-repo/pullrequests/42/comments"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody("{ \"id\": 991 }")));
    }

    /**
     * The circuit breaker keys on this, and it is called on every guarded SCM read — so a null or
     * a full URL here would silently mis-key every circuit in the worker. Nothing else exercises the
     * real implementation: the worker's own tests all use fakes that return a literal.
     */
    @Test
    void reportsTheApiHostAloneNotTheWholeBaseUrl() {
        assertEquals("localhost", diffSource.apiHost());
    }
}
