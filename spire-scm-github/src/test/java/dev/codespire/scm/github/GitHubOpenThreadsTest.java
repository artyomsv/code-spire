package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The unresolved threads of a pull request: all of them, or a failure; never a part. */
class GitHubOpenThreadsTest {

    private WireMockServer api;
    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private void page(String cursor, String nodes, boolean more) {
        api.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("\"cursor\":" + cursor))
                .willReturn(okJson("{\"data\":{\"repository\":{\"pullRequest\":{\"reviewThreads\":{\"pageInfo\":{\"hasNextPage\":" + more
                        + ",\"endCursor\":\"TEST-next\"},\"nodes\":[" + nodes + "]}}}}}")));
    }

    private static String thread(long id, boolean resolved, String author) {
        return "{\"isResolved\":" + resolved + ",\"path\":\"TEST-file\",\"line\":null,\"opened\":{\"nodes\":[{\"databaseId\":" + id
                + ",\"url\":\"https://forge.example.test/TEST#" + id + "\",\"author\":" + author + "}]},"
                + "\"recent\":{\"nodes\":[{\"body\":\"TEST-first\",\"author\":" + author + "},{\"body\":\"TEST-last\",\"author\":null}]}}";
    }

    private List<OpenReviewThread> read() {
        GitHubClient client = new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper());
        return new GitHubCommentSink(client).openThreads(repo, 42).orElseThrow();
    }

    @Test
    void openThreadsOfEveryPageAreReadWithTheirAuthors() {
        page("null", thread(7, false, "{\"databaseId\":900777}") + "," + thread(8, true, "null"), true);
        page("\"TEST-next\"", thread(9, false, "{}"), false);

        assertEquals(List.of(
                new OpenReviewThread("7", "https://forge.example.test/TEST#7", "TEST-file", null, "900777",
                        List.of(new OpenReviewThread.Comment("900777", "TEST-first"), new OpenReviewThread.Comment("", "TEST-last"))),
                new OpenReviewThread("9", "https://forge.example.test/TEST#9", "TEST-file", null, "",
                        List.of(new OpenReviewThread.Comment("", "TEST-first"), new OpenReviewThread.Comment("", "TEST-last")))), read());
    }

    @Test
    void anAnswerThatDoesNotSayWhetherAThreadIsResolvedFailsTheRead() {
        page("null", "{\"path\":\"TEST-file\"}", false);

        assertThrows(IllegalStateException.class, this::read);
    }

    @Test
    void morePagesThanAreReadFailTheRead() {
        page("null", "", true);
        page("\"TEST-next\"", "", true);

        assertThrows(IllegalStateException.class, this::read);
    }
}
