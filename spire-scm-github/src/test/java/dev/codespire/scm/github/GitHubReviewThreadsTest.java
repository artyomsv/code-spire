package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.ReviewThreads;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The review threads of a pull request: all of them, or a failure, never a part; and the writes on one of them. */
class GitHubReviewThreadsTest {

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
        return "{\"id\":\"TEST-node-" + id + "\",\"isResolved\":" + resolved + ",\"resolvedBy\":" + (resolved ? author : "null")
                + ",\"path\":\"TEST-file\",\"line\":null,\"opened\":{\"nodes\":[{\"databaseId\":" + id
                + ",\"url\":\"https://forge.example.test/TEST#" + id + "\",\"author\":" + author + "}]},"
                + "\"recent\":{\"nodes\":[{\"body\":\"TEST-first\",\"author\":" + author + "},{\"body\":\"TEST-last\",\"author\":null}]}}";
    }

    private ReviewThreads threads() {
        return new GitHubReviewThreads(new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper()),
                repo, 42);
    }

    private static OpenReviewThread open(long id, String author) {
        return new OpenReviewThread("TEST-node-" + id, "" + id, "https://forge.example.test/TEST#" + id, "TEST-file", null, author,
                List.of(new OpenReviewThread.Comment(author, "TEST-first"), new OpenReviewThread.Comment("", "TEST-last")));
    }

    private void node(String json) {
        api.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("node(id:"))
                .willReturn(okJson("{\"data\":{\"node\":" + json + "}}")));
    }

    private void resolveAnswers(String data) {
        api.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("resolveReviewThread"))
                .willReturn(okJson("{\"data\":" + data + "}")));
    }

    @Test
    void threadsOfEveryPageAreReadWithTheirAuthorsAndResolvers() {
        page("null", thread(7, false, "{\"databaseId\":900777}") + "," + thread(8, true, "null"), true);
        page("\"TEST-next\"", thread(9, false, "{}") + "," + thread(10, true, "{\"databaseId\":900777}"), false);

        assertEquals(new ReviewThreads.Snapshot(List.of(open(7, "900777"), open(9, "")), Map.of("10", "900777")), threads().read());
    }

    /** GitHub sends comment ids above 32 bits in databaseId, and the review stores the same id from REST. */
    @Test
    void aCommentIdAboveThirtyTwoBitsIsKeptWhole() {
        page("null", thread(5_041_262_865L, false, "{\"databaseId\":900777}"), false);

        assertEquals("5041262865", threads().read().open().getFirst().ref());
    }

    @Test
    void oneThreadIsReadAgainByItsOwnId() {
        node(thread(7, false, "{\"databaseId\":900777}"));

        assertEquals(Optional.of(open(7, "900777")), threads().again(open(7, "900777")));
        api.verify(1, postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(containing("TEST-node-7")));
    }

    @Test
    void aThreadThatIsResolvedOrGoneIsNotOpen() {
        node(thread(7, true, "{\"databaseId\":900123}"));
        assertEquals(Optional.empty(), threads().again(open(7, "900777")));
        node("null");
        assertEquals(Optional.empty(), threads().again(open(7, "900777")));
    }

    @Test
    void aResolveIsOneCallAndNeedsGitHubsWord() {
        resolveAnswers("{\"resolveReviewThread\":{\"thread\":{\"isResolved\":true}}}");
        threads().resolve(open(7, "900777"));
        api.verify(1, postRequestedFor(urlPathEqualTo("/graphql")));

        for (String unconfirmed : List.of("{}", "{\"resolveReviewThread\":null}", "{\"resolveReviewThread\":{\"thread\":{\"isResolved\":false}}}")) {
            resolveAnswers(unconfirmed);
            assertThrows(IllegalStateException.class, () -> threads().resolve(open(7, "900777")), unconfirmed);
        }
    }

    @Test
    void aReplyGoesToTheThreadAndNeverToThePullRequest() {
        String path = "/repos/TEST-owner/TEST-repo/pulls/42/comments/7/replies";
        api.stubFor(post(urlPathEqualTo(path)).willReturn(status(201).withBody("{\"id\":11}")));
        threads().reply(open(7, "900777"), "TEST-reason");
        api.verify(1, postRequestedFor(urlPathEqualTo(path)).withRequestBody(equalToJson("{\"body\":\"TEST-reason\"}")));

        api.stubFor(post(urlPathEqualTo(path)).willReturn(status(404)));
        assertThrows(GitHubApiException.class, () -> threads().reply(open(7, "900777"), "TEST-reason"));
        api.verify(0, postRequestedFor(urlPathEqualTo("/repos/TEST-owner/TEST-repo/issues/42/comments")));
    }

    @Test
    void anAnswerThatDoesNotSayWhetherAThreadIsResolvedFailsTheRead() {
        page("null", "{\"path\":\"TEST-file\"}", false);

        assertThrows(IllegalStateException.class, () -> threads().read());
    }

    @Test
    void morePagesThanAreReadFailTheRead() {
        page("null", "", true);
        page("\"TEST-next\"", "", true);

        assertThrows(IllegalStateException.class, () -> threads().read());
    }
}
