package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.OpenPullRequests;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The list of open pull requests is complete or it is no list (artyomsv/code-spire#777). */
class GitHubOpenPullRequestsTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String PULLS = "/repos/TEST-owner/TEST-repo/pulls";

    private WireMockServer api;
    private GitHubClient client;
    private GitHubPullRequestLander lander;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        client = new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper());
        lander = new GitHubPullRequestLander(client);
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private void page(int page, String body) {
        api.stubFor(get(urlEqualTo(PULLS + "?state=open&sort=created&direction=asc&per_page=100&page=" + page))
                .willReturn(okJson(body)));
    }

    private static String pulls(long first, long last) {
        return LongStream.rangeClosed(first, last).mapToObj(number -> "{\"number\":" + number + "}")
                .collect(Collectors.joining(",", "[", "]"));
    }

    @Test
    void everyPageIsReadUntilAShortOne() {
        page(1, pulls(1, 100));
        page(2, pulls(101, 103));
        OpenPullRequests open = lander.openPullRequests(REPO);
        assertEquals(OpenPullRequests.Answer.COMPLETE, open.answer());
        assertEquals(LongStream.rangeClosed(1, 103).boxed().collect(Collectors.toSet()), open.numbers());
    }

    @Test
    void aRepositoryWithNoOpenPullRequestIsACompleteEmptyList() {
        page(1, "[]");
        assertEquals(OpenPullRequests.complete(Set.of()), lander.openPullRequests(REPO));
    }

    @Test
    void aListLongerThanTheBoundIsCutShortWithNoNumbers() {
        fullPages();
        page(GitHubOpenPullRequests.MAX_PAGES + 1, pulls(3_001, 3_001));
        assertEquals(OpenPullRequests.cutShort(), lander.openPullRequests(REPO));
        api.verify(GitHubOpenPullRequests.MAX_PAGES + 1, getRequestedFor(urlPathEqualTo(PULLS))
                .withQueryParam("state", equalTo("open")));
    }

    /** The bound is over 3,000: with exactly that many the last page is full, and only the next one says it was the last. */
    @Test
    void aListOfExactlyTheBoundIsComplete() {
        fullPages();
        page(GitHubOpenPullRequests.MAX_PAGES + 1, "[]");
        OpenPullRequests open = lander.openPullRequests(REPO);
        assertEquals(OpenPullRequests.Answer.COMPLETE, open.answer());
        assertEquals(3_000, open.numbers().size());
    }

    private void fullPages() {
        for (int page = 1; page <= GitHubOpenPullRequests.MAX_PAGES; page++) {
            page(page, pulls((page - 1) * 100L + 1, page * 100L));
        }
    }

    @Test
    void aPageThatFailsFailsTheWholeRead() {
        page(1, pulls(1, 100));
        api.stubFor(get(urlEqualTo(PULLS + "?state=open&sort=created&direction=asc&per_page=100&page=2"))
                .willReturn(aResponse().withStatus(500)));
        assertThrows(GitHubApiException.class, () -> lander.openPullRequests(REPO));
    }

    @Test
    void anAnswerThatIsNoListOfPullRequestsFailsTheRead() {
        page(1, "{\"message\":\"TEST\"}");
        assertThrows(IllegalStateException.class, () -> lander.openPullRequests(REPO));
        page(1, "[{\"number\":1},{\"title\":\"TEST\"}]");
        assertThrows(IllegalStateException.class, () -> lander.openPullRequests(REPO));
    }

    /** Read as a number, "true" would be pull request 1, and the list would look whole. */
    @ParameterizedTest
    @ValueSource(strings = {"true", "\"2\"", "2.5", "0", "-2", "9223372036854775809"})
    void aNumberThatIsNoWholePositiveOneFailsTheRead(String number) {
        page(1, "[{\"number\":" + number + "}]");
        assertThrows(IllegalStateException.class, () -> lander.openPullRequests(REPO));
    }

    /** The answer about another pull request, or about none, never says how this one ended. */
    @ParameterizedTest
    @ValueSource(strings = {"43", "42.5", "\"42\""})
    void anAnswerAboutAnotherPullRequestFailsTheRead(String number) {
        api.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(okJson(
                "{\"number\":" + number + ",\"state\":\"closed\",\"merged\":true}")));
        assertThrows(IllegalStateException.class, () -> lander.phaseOf(REPO, 42));
    }

    /** The message is logged, so it holds no text that the answer chose. */
    @Test
    void theTextOfAnAnswerIsNotInTheError() {
        api.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(okJson(
                "{\"number\":\"TEST-secret-value\",\"state\":\"closed\",\"merged\":true}")));
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> lander.phaseOf(REPO, 42));
        assertEquals("GitHub answered no valid number for " + REPO.full() + "#42", refused.getMessage());
    }

    /** It has no entries, so only the look at its kind tells it from a repository with no open pull request. */
    @Test
    void anEmptyObjectIsNoEmptyList() {
        page(1, "{}");
        assertThrows(IllegalStateException.class, () -> lander.openPullRequests(REPO));
    }

    /** The limit of a request ends with its headers, so a body that stalls needs the limit of the whole call. */
    @Test
    void aBodyThatStallsEndsAtTheLimit() {
        api.stubFor(get(urlPathEqualTo(PULLS)).willReturn(slowly(pulls(1, 3))));
        api.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(slowly("{\"number\":42,\"state\":\"open\"}")));
        Duration limit = Duration.ofMillis(500);
        assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
            assertThrows(UncheckedIOException.class, () -> new GitHubOpenPullRequests(client, limit).read(REPO));
            assertThrows(UncheckedIOException.class, () -> new GitHubOnePullRequest(client).phaseOf(REPO, 42, limit));
        });
    }

    private static ResponseDefinitionBuilder slowly(String body) {
        return okJson(body).withChunkedDribbleDelay(4, 20_000);
    }

    private PullRequestPhase phaseOf(String fields) {
        api.stubFor(get(urlEqualTo(PULLS + "/42")).willReturn(okJson("{\"number\":42" + fields + "}")));
        return lander.phaseOf(REPO, 42);
    }

    @Test
    void onePullRequestSaysHowItEnded() {
        assertEquals(PullRequestPhase.MERGED, phaseOf(",\"state\":\"closed\",\"merged\":true"));
        assertEquals(PullRequestPhase.CLOSED, phaseOf(",\"state\":\"closed\",\"merged\":false"));
        assertEquals(PullRequestPhase.OPEN, phaseOf(",\"state\":\"open\",\"merged\":false"));
    }

    /** Without "merged" a merge cannot be told from a close. */
    @Test
    void anAnswerWithoutMergedIsNotKnown() {
        assertEquals(PullRequestPhase.UNKNOWN, phaseOf(",\"state\":\"closed\""));
    }
}
