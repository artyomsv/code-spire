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

class BitbucketCloudPostingHeadTest extends BitbucketCloudApiFixture {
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
        org.junit.jupiter.api.Assertions.assertFalse(pr.openAt("different"));
        assertEquals("Add feature", pr.title());
        assertEquals("abc123def456", pr.headCommit());
        assertEquals("author-1", pr.author().providerUserId());
    }

}
