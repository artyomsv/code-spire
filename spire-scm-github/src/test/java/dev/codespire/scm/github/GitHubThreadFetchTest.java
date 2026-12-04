package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.ThreadTranscript;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubThreadFetchTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void fetchThreadFiltersToTheThreadAndReadsTheAnchor() throws Exception {
        GitHubClient client = mock(GitHubClient.class);
        when(client.getJson("/user")).thenReturn(mapper.readTree("{\"login\":\"code-spire\"}"));
        when(client.getJson("/repos/artyomsv/spire-test/pulls/5/comments?per_page=100&page=1")).thenReturn(mapper.readTree("""
                [ { "id": 100, "in_reply_to_id": null, "path": "src/App.java", "original_line": 42,
                    "commit_id": "abc123", "body": "possible NPE", "user": { "login": "code-spire" },
                    "created_at": "2026-07-16T10:00:00Z" },
                  { "id": 200, "in_reply_to_id": 100, "body": "why?", "user": { "login": "octocat", "id": 583231 },
                    "created_at": "2026-07-16T10:01:00Z" },
                  { "id": 999, "in_reply_to_id": 500, "body": "other thread", "user": { "login": "x" },
                    "created_at": "2026-07-16T10:02:00Z" } ]
                """));

        GitHubCommentSink sink = new GitHubCommentSink(client);
        ThreadTranscript t = sink.fetchThread(new RepoRef("artyomsv", "spire-test"), 5, new ThreadRef("100"));

        assertEquals("src/App.java", t.path());
        assertEquals(42, t.line());
        assertEquals("abc123", t.commit());
        assertEquals(2, t.messages().size());                 // 100 + 200, not 999
        assertTrue(t.messages().get(0).fromBot());            // code-spire == token owner
        assertFalse(t.messages().get(1).fromBot());
        assertEquals("why?", t.messages().get(1).text());
        assertEquals("583231", t.messages().get(1).authorId(), "the stable id a reply's push access is read by (6b)");
    }

    @Test
    void aTransientFailureResolvingTheBotLoginStillReturnsTheThread() throws Exception {
        GitHubClient client = mock(GitHubClient.class);
        // GitHub 503s on the non-essential /user lookup — the follow-up must still be answerable.
        when(client.getJson("/user")).thenThrow(new GitHubApiException(503, "GET", "/user", "Unicorn"));
        when(client.getJson("/repos/artyomsv/spire-test/pulls/5/comments?per_page=100&page=1")).thenReturn(mapper.readTree("""
                [ { "id": 100, "in_reply_to_id": null, "path": "src/App.java", "original_line": 42,
                    "commit_id": "abc123", "body": "@code-spire what about this?", "user": { "login": "octocat" },
                    "created_at": "2026-07-16T10:00:00Z" } ]
                """));

        GitHubCommentSink sink = new GitHubCommentSink(client);
        ThreadTranscript t = sink.fetchThread(new RepoRef("artyomsv", "spire-test"), 5, new ThreadRef("100"));

        assertEquals("src/App.java", t.path());
        assertEquals("abc123", t.commit());
        assertEquals(1, t.messages().size());
        assertFalse(t.messages().get(0).fromBot());           // login unknown -> best-effort, not the bot
    }

    @Test
    void fetchThreadFallsBackToIssueCommentsWhenNoRootMatchesAReviewComment() throws Exception {
        // The root id (555) is a plain top-level PR comment (topLevel AuthorReplied) -- it never
        // appears among the review (inline) comments, so fetchThread must fall back to the
        // issue-comment tail: the root plus every later comment, no code anchor.
        GitHubClient client = mock(GitHubClient.class);
        when(client.getJson("/user")).thenReturn(mapper.readTree("{\"login\":\"code-spire\"}"));
        when(client.getJson("/repos/artyomsv/spire-test/pulls/5/comments?per_page=100&page=1"))
                .thenReturn(mapper.readTree("""
                        [ { "id": 100, "in_reply_to_id": null, "path": "src/App.java", "original_line": 42,
                            "commit_id": "abc123", "body": "possible NPE", "user": { "login": "code-spire" } } ]
                        """));
        when(client.getJson("/repos/artyomsv/spire-test/issues/5/comments?per_page=100&page=1"))
                .thenReturn(mapper.readTree("""
                        [ { "id": 555, "body": "looks wrong to me", "user": { "login": "octocat" } },
                          { "id": 556, "body": "actually you're right", "user": { "login": "code-spire" } },
                          { "id": 557, "body": "fixed, thanks", "user": { "login": "octocat" } } ]
                        """));

        GitHubCommentSink sink = new GitHubCommentSink(client);
        ThreadTranscript t = sink.fetchThread(new RepoRef("artyomsv", "spire-test"), 5, new ThreadRef("555"));

        assertNull(t.path());
        assertEquals(0, t.line());
        assertNull(t.commit());
        assertEquals(3, t.messages().size());
        assertEquals("looks wrong to me", t.messages().get(0).text());
        assertFalse(t.messages().get(0).fromBot());
        assertTrue(t.messages().get(1).fromBot());             // code-spire == token owner
        assertEquals("fixed, thanks", t.messages().get(2).text());
    }
}
