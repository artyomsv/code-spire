package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadResolvedBy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Round-aware re-review, slice 3: GitHub says who resolved each review thread, so a person's resolve declines. */
class GitHubResolvedThreadsTest {

    private WireMockServer wireMock;
    private GitHubClient client;
    private final RepoRef repo = new RepoRef("ws", "repo");

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        client = new GitHubClient(new GitHubConfig(wireMock.baseUrl(), "test-token", "unused"), new ObjectMapper());
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    private void page(String cursorMatch, String nodes, boolean hasNext) {
        wireMock.stubFor(post(urlPathEqualTo("/graphql"))
                .withRequestBody(containing("reviewThreads"))
                .withRequestBody(containing(cursorMatch))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"data\":{\"repository\":{\"pullRequest\":{\"reviewThreads\":{"
                                + "\"pageInfo\":{\"hasNextPage\":" + hasNext + ",\"endCursor\":\"TEST-c1\"},"
                                + "\"nodes\":[" + nodes + "]}}}}}")));
    }

    private static String thread(long rootId, boolean resolved, String resolvedBy) {
        return "{\"id\":\"RT_" + rootId + "\",\"isResolved\":" + resolved + ",\"resolvedBy\":" + resolvedBy
                + ",\"comments\":{\"nodes\":[{\"databaseId\":" + rootId + "}]}}";
    }

    private Map<String, ThreadResolvedBy> read() {
        return new GitHubCommentSink(client).resolvedThreads(repo, 1L);
    }

    @Test
    void aResolvedThreadNamesWhoResolvedIt() {
        page("\"cursor\":null", thread(42, true, "{\"login\":\"TEST-dev\",\"databaseId\":9001}"), false);

        assertEquals(Map.of("42", new ThreadResolvedBy("9001", "TEST-dev")), read());
    }

    @Test
    void anOpenThreadIsLeftOut() {
        page("\"cursor\":null", thread(42, false, "null"), false);

        assertEquals(Map.of(), read());
    }

    @Test
    void aResolvedThreadWithoutResolverIsLeftOut() {
        page("\"cursor\":null", thread(42, true, "null"), false);

        assertEquals(Map.of(), read());
    }

    @Test
    void pagesAreFollowed() {
        page("\"cursor\":null", thread(42, true, "{\"login\":\"TEST-dev\",\"databaseId\":9001}"), true);
        page("\"cursor\":\"TEST-c1\"", thread(43, true, "{\"login\":\"TEST-owner\",\"databaseId\":9002}"),
                false);

        assertEquals(Map.of("42", new ThreadResolvedBy("9001", "TEST-dev"),
                "43", new ThreadResolvedBy("9002", "TEST-owner")), read());
    }
}
