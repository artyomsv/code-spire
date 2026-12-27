package dev.codespire.scm.gitlab;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DiffSource + CommentSink against a WireMock GitLab (request shapes per SCM-MAPPING §GitLab). */
class GitLabApiTest {

    @Test void readsTheExactEncodedBranchHeadForResume() {
        server.stubFor(get(urlEqualTo("/projects/TEST-owner%2FTEST-repo/repository/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/branch\",\"commit\":{\"id\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}}")));
        assertEquals("b".repeat(40),diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }
    @Test void anotherBranchCannotSupplyTheResumeHead() {
        server.stubFor(get(urlEqualTo("/projects/TEST-owner%2FTEST-repo/repository/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/other\",\"commit\":{\"id\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}}")));
        assertThrows(IllegalStateException.class,()->diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }
    @Test void malformedCommitCannotSupplyTheResumeHead() {
        server.stubFor(get(urlEqualTo("/projects/TEST-owner%2FTEST-repo/repository/branches/TEST%2Fbranch")).willReturn(aResponse().withStatus(200).withBody("{\"name\":\"TEST/branch\",\"commit\":{\"id\":\"TEST-not-a-commit\"}}")));
        assertThrows(IllegalStateException.class,()->diffSource.fetchBranchHead(new RepoRef("TEST-owner","TEST-repo"),"TEST/branch"));
    }

    private static WireMockServer server;
    private static GitLabDiffSource diffSource;
    private static GitLabClient client;
    private GitLabCommentSink commentSink;
    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");
    // GitLab addresses the project by URL-encoded full path.
    private static final String MR = "/projects/sandbox%2Fdemo-repo/merge_requests/42";

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        client = new GitLabClient(
                new GitLabConfig("http://localhost:" + server.port(), "test-token"),
                new ObjectMapper());
        diffSource = new GitLabDiffSource(client);
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    @BeforeEach
    void reset() {
        server.resetAll();
        // A fresh sink per test: it caches the MR's diff_refs for the life of a review, so a shared
        // instance would carry one test's SHAs into the next.
        commentSink = new GitLabCommentSink(client);
    }

    /**
     * The base/start/head triple GitLab's position requires. The sink reads it from the merge
     * request itself, so the SPI never has to carry a provider-shaped SHA triple.
     */
    private void stubDiffRefs(String baseSha, String startSha, String headSha) {
        server.stubFor(get(urlEqualTo(MR)).willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("{ \"iid\": 42, \"diff_refs\": { \"base_sha\": \"" + baseSha
                        + "\", \"start_sha\": \"" + startSha + "\", \"head_sha\": \"" + headSha + "\" } }")));
    }

    @Test
    void encodesNestedGroupProjectPath() {
        // group/subgroup/project -> the whole namespace is one URL-encoded segment.
        assertEquals("/projects/group%2Fsubgroup%2Fproject/merge_requests/7",
                GitLabDiffSource.mrPath(new RepoRef("group", "subgroup/project"), 7));
    }

    @Test
    void fetchesMergeRequest() {
        server.stubFor(get(urlEqualTo(MR))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "iid": 42, "title": "Add feature", "state": "opened", "description": "desc",
                          "source_branch": "feature/x", "target_branch": "main",
                          "diff_refs": { "base_sha": "base000", "start_sha": "start000", "head_sha": "abc123def456" },
                          "author": { "id": 5150, "username": "jdoe", "name": "Jane Doe" },
                          "web_url": "https://gitlab.com/sandbox/demo-repo/-/merge_requests/42" }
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
    void fetchesAndParsesDiffCarryingItsHeadCommit() {
        server.stubFor(get(urlEqualTo(MR + "/changes"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "diff_refs": { "base_sha": "base000", "start_sha": "start000", "head_sha": "abc123def456" },
                          "overflow": false,
                          "changes": [
                            { "old_path": "src/App.java", "new_path": "src/App.java",
                              "new_file": false, "deleted_file": false, "renamed_file": false,
                              "diff": "@@ -1,2 +1,2 @@\\n keep\\n-old\\n+new\\n" }
                          ] }
                        """)));

        Diff diff = diffSource.fetchDiff(REPO, 42, "abc123def456");
        assertEquals(1, diff.files().size());
        assertEquals("src/App.java", diff.files().getFirst().newPath());
        // The base/start SHAs GitLab also needs are the sink's to fetch; the diff carries the head.
        assertEquals("abc123def456", diff.headCommit());
    }

    @Test
    void notFoundDiffSurfacesAs404() {
        server.stubFor(get(urlEqualTo(MR + "/changes")).willReturn(aResponse().withStatus(404)));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "gone"));
        assertTrue(e.isNotFound()); // force-pushed-away commit -> treat as superseded
    }

    @Test
    void postsSummaryAsNote() {
        server.stubFor(post(urlEqualTo(MR + "/notes"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{ \"id\": 991 }")));
        CommentRef ref = commentSink.postSummary(REPO, 42, "**Summary**");
        assertEquals("991", ref.commentId());
        server.verify(postRequestedFor(urlEqualTo(MR + "/notes"))
                .withRequestBody(equalToJson("{ \"body\": \"**Summary**\" }")));
    }

    @Test
    void postsInlineCommentOnNewSideWithNewLineOnly() {
        stubDiscussionCreated();
        commentSink.postInline(REPO, 42, "head1",
                new InlineAnchor("src/App.java", "src/App.java", null, 7, Side.NEW), "note");
        server.verify(postRequestedFor(urlEqualTo(MR + "/discussions"))
                .withRequestBody(equalToJson("""
                        { "body": "note", "position": { "position_type": "text",
                          "base_sha": "base1", "start_sha": "start1", "head_sha": "head1",
                          "old_path": "src/App.java", "new_path": "src/App.java", "new_line": 7 } }
                        """)));
    }

    @Test
    void postsInlineCommentOnOldSideWithOldLineOnly() {
        stubDiscussionCreated();
        commentSink.postInline(REPO, 42, "head1",
                new InlineAnchor("src/App.java", "src/App.java", 5, null, Side.OLD), "removed?");
        server.verify(postRequestedFor(urlEqualTo(MR + "/discussions"))
                .withRequestBody(equalToJson("""
                        { "body": "removed?", "position": { "position_type": "text",
                          "base_sha": "base1", "start_sha": "start1", "head_sha": "head1",
                          "old_path": "src/App.java", "new_path": "src/App.java", "old_line": 5 } }
                        """)));
    }

    @Test
    void postsInlineCommentOnContextWithBothLines() {
        stubDiscussionCreated();
        commentSink.postInline(REPO, 42, "head1",
                new InlineAnchor("src/App.java", "src/App.java", 4, 6, Side.NEW), "context");
        server.verify(postRequestedFor(urlEqualTo(MR + "/discussions"))
                .withRequestBody(equalToJson("""
                        { "body": "context", "position": { "position_type": "text",
                          "base_sha": "base1", "start_sha": "start1", "head_sha": "head1",
                          "old_path": "src/App.java", "new_path": "src/App.java", "old_line": 4, "new_line": 6 } }
                        """)));
    }

    @Test
    void postsMultiLineRangeAsLineRange() {
        server.stubFor(post(urlEqualTo(MR + "/discussions")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("{ \"id\": \"DISC1\", \"notes\": [ { \"id\": 100 } ] }")));

        InlineAnchor range = new InlineAnchor("src/App.java", "src/App.java", null, 10, Side.NEW, 14);
        stubDiffRefs("base000", "start000", "abc123");
        commentSink.postInline(REPO, 42, "abc123", range, "range finding");

        server.verify(postRequestedFor(urlEqualTo(MR + "/discussions")).withRequestBody(equalToJson("""
                { "body": "range finding",
                  "position": { "position_type": "text", "base_sha": "base000", "start_sha": "start000",
                    "head_sha": "abc123", "old_path": "src/App.java", "new_path": "src/App.java", "new_line": 10,
                    "line_range": { "start": { "type": "new", "new_line": 10 },
                                    "end": { "type": "new", "new_line": 14 } } } }""", true, true)));
    }

    @Test
    void inlineReturnsNoteIdAndDiscussionThread() {
        stubDiscussionCreated();
        CommentRef ref = commentSink.postInline(REPO, 42, "h",
                new InlineAnchor("src/App.java", "src/App.java", null, 7, Side.NEW), "note");
        assertEquals("501", ref.commentId());               // first note id
        assertEquals("abcd1234", ref.thread().value());     // discussion_id, not a comment id
    }

    @Test
    void replyPostsToTheDiscussionNotesEndpoint() {
        server.stubFor(post(urlEqualTo(MR + "/discussions/abcd1234/notes"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{ \"id\": 993 }")));
        commentSink.replyInThread(REPO, 42, new ThreadRef("abcd1234"), "answer");
        server.verify(postRequestedFor(urlEqualTo(MR + "/discussions/abcd1234/notes"))
                .withRequestBody(equalToJson("{ \"body\": \"answer\" }")));
    }

    @Test
    void fetchesPullRequestAuthorWithoutEmail() {
        server.stubFor(get(urlEqualTo(MR))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "iid": 42, "author": { "id": 9001, "username": "jdoe", "name": "Jane Doe" } }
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
                        { "id": 40727, "username": "spire-bot", "name": "Code Spire Bot" }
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
        GitLabApiException e = assertThrows(GitLabApiException.class, () -> diffSource.whoami());
        assertEquals(401, e.status());
    }

    @Test
    void assertRepoAccessibleReturnsOnA200() {
        server.stubFor(get(urlEqualTo("/projects/acme%2Fwidgets")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json").withBody("{ \"id\": 1 }")));
        diffSource.assertRepoAccessible(new RepoRef("acme", "widgets"));
    }

    @Test
    void assertRepoAccessibleThrowsNotFoundOn404() {
        server.stubFor(get(urlEqualTo("/projects/acme%2Fghost")).willReturn(aResponse().withStatus(404)));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> diffSource.assertRepoAccessible(new RepoRef("acme", "ghost")));
        assertTrue(e.isNotFound());
    }

    // --- redirect + error handling (security review L5/L7) ---

    @Test
    void followsSameHostRedirectOnGet() {
        server.stubFor(get(urlEqualTo(MR + "/changes"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "/moved-diff")));
        server.stubFor(get(urlEqualTo("/moved-diff"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "diff_refs": { "base_sha": "b", "start_sha": "s", "head_sha": "h" },
                          "changes": [ { "old_path": "a.java", "new_path": "a.java",
                            "diff": "@@ -1 +1 @@\\n-old\\n+new\\n" } ] }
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
        server.stubFor(get(urlEqualTo(MR + "/changes"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "http://")));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123def456"));
        assertTrue(e.getMessage().contains("unparseable redirect target refused"));
    }

    @Test
    void crossHostRedirectToLoopbackIsRefused() {
        // 127.0.0.1 differs from the configured base host (localhost) -> SSRF guard applies
        server.stubFor(get(urlEqualTo(MR + "/changes"))
                .willReturn(aResponse().withStatus(302)
                        .withHeader("Location", "http://127.0.0.1:" + server.port() + "/loop")));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123def456"));
        assertTrue(e.getMessage().contains("non-public address refused"));
    }

    @Test
    void redirectOnPostIsRefused() {
        // replaying a POST against a Location could double-post the comment
        server.stubFor(post(urlEqualTo(MR + "/notes"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", "/elsewhere")));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> commentSink.postSummary(REPO, 42, "**Summary**"));
        assertEquals(302, e.status());
        assertTrue(e.getMessage().contains("redirect on POST refused"));
    }

    @Test
    void errorResponsesCarryATruncatedBodySnippet() {
        server.stubFor(get(urlEqualTo(MR))
                .willReturn(aResponse().withStatus(400)
                        .withBody("{\"message\": \"line must be part of the diff\"}")));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> commentSink.getPullRequestAuthor(REPO, 42));
        assertEquals(400, e.status());
        assertTrue(e.getMessage().contains("line must be part of the diff"));
    }

    @Test
    void rateLimitSurfacesAs429() {
        server.stubFor(get(urlEqualTo(MR)).willReturn(aResponse().withStatus(429)));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> commentSink.getPullRequestAuthor(REPO, 42));
        assertTrue(e.isRateLimited());
    }

    @Test
    void rateLimitCarriesRetryAfter() {
        server.stubFor(get(urlEqualTo(MR + "/changes")).willReturn(aResponse()
                .withStatus(429).withHeader("Retry-After", "42").withBody("{}")));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123"));
        assertEquals(429, e.status());
        assertTrue(e.isRateLimited());
        assertEquals(42, e.retryAfterSeconds());
    }

    /** The date wins over the reset of the window, which can be earlier. */
    @Test
    void aBranchHeadThatIsLimitedUntilADateCarriesIt() {
        Instant now = Instant.now();
        server.stubFor(get(urlEqualTo("/projects/sandbox%2Fdemo-repo/repository/branches/main")).willReturn(aResponse()
                .withStatus(429).withHeader("Retry-After", RFC_1123_DATE_TIME.format(now.plusSeconds(1200).atOffset(ZoneOffset.UTC)))
                .withHeader("RateLimit-Reset", String.valueOf(now.getEpochSecond() + 60)).withBody("{}")));
        GitLabApiException e = assertThrows(GitLabApiException.class, () -> diffSource.fetchBranchHead(REPO, "main"));
        assertTrue(e.isRateLimited());
        assertTrue(e.retryAfterSeconds() > 1100 && e.retryAfterSeconds() <= 1200, "waits " + e.retryAfterSeconds());
    }

    @Test
    void rateLimitFallsBackToRateLimitReset() {
        long resetEpoch = Instant.now().getEpochSecond() + 120;
        server.stubFor(get(urlEqualTo(MR + "/changes")).willReturn(aResponse()
                .withStatus(429).withHeader("RateLimit-Reset", String.valueOf(resetEpoch)).withBody("{}")));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> diffSource.fetchDiff(REPO, 42, "abc123"));
        assertEquals(429, e.status());
        assertTrue(e.isRateLimited());
        assertTrue(e.retryAfterSeconds() > 0 && e.retryAfterSeconds() <= 120,
                "expected a positive, bounded retryAfterSeconds but got " + e.retryAfterSeconds());
    }

    @Test
    void malformed2xxWithoutIdIsRejected() {
        server.stubFor(post(urlEqualTo(MR + "/notes"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{}")));
        GitLabApiException e = assertThrows(GitLabApiException.class,
                () -> commentSink.postSummary(REPO, 42, "**Summary**"));
        assertTrue(e.getMessage().contains("no id"));
    }

    private void stubDiscussionCreated() {
        stubDiffRefs("base1", "start1", "head1");
        server.stubFor(post(urlEqualTo(MR + "/discussions"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        { "id": "abcd1234", "notes": [ { "id": 501 } ] }
                        """)));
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
