package dev.codespire.scm.gitlab;

import dev.codespire.contract.scm.PullRequest;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitLabPostingHeadTest extends GitLabApiFixture {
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
        org.junit.jupiter.api.Assertions.assertFalse(pr.openAt("different"));
        assertEquals("Add feature", pr.title());
        assertEquals("feature/x", pr.sourceBranch());
        assertEquals("main", pr.targetBranch());
        assertEquals("abc123def456", pr.headCommit());
        assertEquals("5150", pr.author().providerUserId());
        assertEquals("jdoe", pr.author().username());
    }

}
