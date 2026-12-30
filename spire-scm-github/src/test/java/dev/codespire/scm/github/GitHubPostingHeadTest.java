package dev.codespire.scm.github;

import dev.codespire.contract.scm.PullRequest;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubPostingHeadTest extends GitHubApiFixture {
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
        org.junit.jupiter.api.Assertions.assertFalse(pr.openAt("different"));
        assertEquals("Add feature", pr.title());
        assertEquals("feature/x", pr.sourceBranch());
        assertEquals("main", pr.targetBranch());
        assertEquals("abc123def456", pr.headCommit());
        assertEquals("5150", pr.author().providerUserId());
        assertEquals("jdoe", pr.author().username());
    }

}
