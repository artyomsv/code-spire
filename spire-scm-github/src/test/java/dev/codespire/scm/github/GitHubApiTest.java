package dev.codespire.scm.github;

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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DiffSource + CommentSink against a WireMock GitHub (request shapes per SCM-MAPPING §GitHub). */
class GitHubApiTest {

    @Test void readsTheExactEncodedBranchHeadForResume() {
        server.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/branch\",\"commit\":{\"sha\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}}")));
        assertEquals("b".repeat(40),diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }
    @Test void anotherBranchCannotSupplyTheResumeHead() {
        server.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/other\",\"commit\":{\"sha\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}}")));
        assertThrows(IllegalStateException.class,()->diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }
    @Test void malformedCommitCannotSupplyTheResumeHead() {
        server.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/branch\",\"commit\":{\"sha\":\"TEST-not-a-commit\"}}")));
        assertThrows(IllegalStateException.class,()->diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }

    private static WireMockServer server;
    private static GitHubDiffSource diffSource;
    private static GitHubCommentSink commentSink;
    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        GitHubClient client = new GitHubClient(
                new GitHubConfig("http://localhost:" + server.port(), "test-token", "test-secret"),
                new ObjectMapper());
        diffSource = new GitHubDiffSource(client);
        commentSink = new GitHubCommentSink(client);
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
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "number": 42, "title": "Add feature", "state": "open", "body": "desc",
                          "head": { "ref": "feature/x", "sha": "abc123def456" },
                          "base": { "ref": "main", "sha": "base000" },
                          "user": { "id": 5150, "login": "jdoe" },
                          "html_url": "https://github.com/sandbox/demo-repo/pull/42" }
                        """)));

        PullRequest pr = diffSource.fetchPullRequest(REPO, 42);
        assertTrue(pr.openAt("abc123def456"));
        assertEquals("Add feature", pr.title());
        assertEquals("feature/x", pr.sourceBranch());
        assertEquals("main", pr.targetBranch());
        assertEquals("abc123def456", pr.headCommit());
        assertEquals("5150", pr.author().providerUserId());
        assertEquals("jdoe", pr.author().username());
    }

    @Test
    void fetchesAndParsesDiff() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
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
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(404)));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "gone"));
        assertTrue(e.isNotFound()); // force-pushed-away commit -> treat as superseded
    }

    @Test
    void postsSummaryAsIssueComment() {
        server.stubFor(post(urlEqualTo("/repos/sandbox/demo-repo/issues/42/comments"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{ \"id\": 991 }")));
        CommentRef ref = commentSink.postSummary(REPO, 42, "**Summary**");
        assertEquals("991", ref.commentId());
        server.verify(postRequestedFor(urlEqualTo("/repos/sandbox/demo-repo/issues/42/comments"))
                .withRequestBody(equalToJson("{ \"body\": \"**Summary**\" }")));
    }

    @Test
    void postsInlineCommentOnNewSideAsRight() {
        stubReviewCommentCreated();
        commentSink.postInline(REPO, 42, "abc",
                new InlineAnchor("src/App.java", "src/App.java", null, 7, Side.NEW), "note");
        server.verify(postRequestedFor(urlEqualTo("/repos/sandbox/demo-repo/pulls/42/comments"))
                .withRequestBody(equalToJson("""
                        { "body": "note", "commit_id": "abc", "path": "src/App.java", "line": 7, "side": "RIGHT" }
                        """)));
    }

    @Test
    void postsInlineCommentOnOldSideAsLeft() {
        stubReviewCommentCreated();
        commentSink.postInline(REPO, 42, "abc",
                new InlineAnchor("src/App.java", "src/App.java", 5, null, Side.OLD), "removed?");
        server.verify(postRequestedFor(urlEqualTo("/repos/sandbox/demo-repo/pulls/42/comments"))
                .withRequestBody(equalToJson("""
                        { "body": "removed?", "commit_id": "abc", "path": "src/App.java", "line": 5, "side": "LEFT" }
                        """)));
    }

    @Test
    void multiLineAnchorPostsAGitHubRangeComment() {
        stubReviewCommentCreated();
        commentSink.postInline(REPO, 42, "abc",
                new InlineAnchor("src/App.java", "src/App.java", null, 5, Side.NEW, 8), "note");
        server.verify(postRequestedFor(urlEqualTo("/repos/sandbox/demo-repo/pulls/42/comments"))
                .withRequestBody(equalToJson("""
                        { "body": "note", "commit_id": "abc", "path": "src/App.java",
                          "start_line": 5, "start_side": "RIGHT", "line": 8, "side": "RIGHT" }
                        """)));
    }

    @Test
    void replyPostsToTheRepliesEndpoint() {
        server.stubFor(post(urlEqualTo("/repos/sandbox/demo-repo/pulls/42/comments/77/replies"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{ \"id\": 993 }")));
        commentSink.replyInThread(REPO, 42, new ThreadRef("77"), "answer");
        server.verify(postRequestedFor(urlEqualTo("/repos/sandbox/demo-repo/pulls/42/comments/77/replies"))
                .withRequestBody(equalToJson("{ \"body\": \"answer\" }")));
    }

    @Test
    void replyOn404FallsBackToATopLevelIssueComment() {
        // "555" is a summary-thread ref (a topLevel AuthorReplied's routed thread) -- it addresses no
        // review comment, so the replies endpoint 404s and the reply becomes a fresh issue comment.
        server.stubFor(post(urlEqualTo("/repos/sandbox/demo-repo/pulls/42/comments/555/replies"))
                .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/json")
                        .withBody("{ \"message\": \"Not Found\" }")));
        server.stubFor(post(urlEqualTo("/repos/sandbox/demo-repo/issues/42/comments"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{ \"id\": 994 }")));

        CommentRef ref = commentSink.replyInThread(REPO, 42, new ThreadRef("555"), "actually you're right");

        assertEquals("994", ref.commentId());
        assertEquals("555", ref.thread().value(), "the thread stays the summary ref, not the new comment's id");
        server.verify(postRequestedFor(urlEqualTo("/repos/sandbox/demo-repo/issues/42/comments"))
                .withRequestBody(equalToJson("{ \"body\": \"actually you're right\" }")));
    }

    @Test
    void fetchesPullRequestAuthorWithoutEmail() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "number": 42, "user": { "id": 9001, "login": "jdoe" } }
                        """)));
        var author = commentSink.getPullRequestAuthor(REPO, 42);
        assertEquals("9001", author.providerUserId());
        assertEquals("jdoe", author.username());
        assertNull(author.email()); // never carried (SCM-MAPPING §1)
    }

    @Test
    void whoamiResolvesTheTokenOwner() {
        server.stubFor(get(urlEqualTo("/user"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "id": 40727, "login": "spire-bot", "name": "Code Spire Bot" }
                        """)));
        var me = diffSource.whoami();
        assertEquals("40727", me.providerUserId()); // the stable numeric id -> bot account id
        assertEquals("spire-bot", me.username());
        assertEquals("Code Spire Bot", me.displayName());
        assertNull(me.email());
    }

    @Test
    void whoamiOnBadTokenSurfacesAs401() {
        server.stubFor(get(urlEqualTo("/user")).willReturn(aResponse().withStatus(401)));
        GitHubApiException e = assertThrows(GitHubApiException.class, () -> diffSource.whoami());
        assertEquals(401, e.status());
    }

    @Test
    void assertRepoAccessibleReturnsOnA200() {
        server.stubFor(get(urlEqualTo("/repos/acme/widgets")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json").withBody("{ \"full_name\": \"acme/widgets\" }")));
        diffSource.assertRepoAccessible(new RepoRef("acme", "widgets")); // no throw
    }

    @Test
    void assertRepoAccessibleThrowsNotFoundOn404() {
        server.stubFor(get(urlEqualTo("/repos/acme/ghost")).willReturn(aResponse().withStatus(404)));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.assertRepoAccessible(new RepoRef("acme", "ghost")));
        assertTrue(e.isNotFound());
    }

    // --- redirect + error handling (security review L5/L7) ---

    @Test
    void followsSameHostRedirectOnGet() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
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

    @Test
    void crossHostRedirectToLoopbackIsRefused() {
        // 127.0.0.1 differs from the configured base host (localhost) -> SSRF guard applies
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(302)
                        .withHeader("Location", "http://127.0.0.1:" + server.port() + "/loop")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123def456"));
        assertTrue(e.getMessage().contains("non-public address refused"));
    }

    /**
     * {@code URI#resolve} throws an unchecked IllegalArgumentException on this Location. Unclassified,
     * it escapes every caller's ScmApiException handling — no retry decision, no 404/401 degradation —
     * and surfaces as an unhandled failure instead of one the pipeline knows how to absorb.
     */
    @Test
    void refusesAnUnparseableRedirectTarget() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "http://")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123def456"));
        assertTrue(e.getMessage().contains("unparseable redirect target refused"));
    }

    @Test
    void redirectOnPostIsRefused() {
        // replaying a POST against a Location could double-post the comment
        server.stubFor(post(urlEqualTo("/repos/sandbox/demo-repo/issues/42/comments"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "/elsewhere")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> commentSink.postSummary(REPO, 42, "**Summary**"));
        assertEquals(302, e.status());
        assertTrue(e.getMessage().contains("redirect on POST refused"));
    }

    @Test
    void errorResponsesCarryATruncatedBodySnippet() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(422)
                        .withBody("{\"message\": \"line must be part of the diff\"}")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> commentSink.getPullRequestAuthor(REPO, 42));
        assertEquals(422, e.status());
        assertTrue(e.getMessage().contains("line must be part of the diff"));
    }

    @Test
    void rateLimitSurfacesAs429() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(429)));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> commentSink.getPullRequestAuthor(REPO, 42));
        assertTrue(e.isRateLimited());
    }

    @Test
    void secondaryRateLimit403WithRetryAfterIsRateLimited() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(403)
                        .withHeader("Retry-After", "37")
                        .withBody("You have exceeded a secondary rate limit.")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchPullRequest(REPO, 42));
        assertTrue(e.isRateLimited());
        assertEquals(37, e.retryAfterSeconds());
    }

    @Test
    void rateLimit403WithZeroRemainingHeaderIsRateLimited() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(403)
                        .withHeader("x-ratelimit-remaining", "0")
                        .withBody("API rate limit exceeded")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchPullRequest(REPO, 42));
        assertTrue(e.isRateLimited());
        assertNull(e.retryAfterSeconds());
    }

    @Test
    void permission403IsNotRateLimited() {
        server.stubFor(get(urlEqualTo("/repos/sandbox/demo-repo/pulls/42"))
                .willReturn(aResponse().withStatus(403)
                        .withBody("Resource not accessible by integration")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> diffSource.fetchPullRequest(REPO, 42));
        assertFalse(e.isRateLimited());
    }

    @Test
    void graphQlRateLimitedErrorIsRateLimited() {
        server.stubFor(post(urlPathEqualTo("/graphql"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"errors\":[{\"type\":\"RATE_LIMITED\",\"message\":\"API rate limit exceeded\"}]}")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> commentSink.resolveThread(REPO, 42, new ThreadRef("42")));
        assertTrue(e.isRateLimited());
    }

    @Test
    void malformed2xxWithoutCommentIdIsRejected() {
        server.stubFor(post(urlEqualTo("/repos/sandbox/demo-repo/issues/42/comments"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{}")));
        GitHubApiException e = assertThrows(GitHubApiException.class,
                () -> commentSink.postSummary(REPO, 42, "**Summary**"));
        assertTrue(e.getMessage().contains("no comment id"));
    }

    private void stubReviewCommentCreated() {
        server.stubFor(post(urlEqualTo("/repos/sandbox/demo-repo/pulls/42/comments"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{ \"id\": 992 }")));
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
