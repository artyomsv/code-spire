package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.ReviewRead;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Locale;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A read of the checks says that the pull request ended, whatever else it could not read (artyomsv/code-spire#777). */
class GitHubEndedPullRequestTest {

    private static final String GREEN_BUILD = RollupJson.run("build", "SUCCESS").json();
    private WireMockServer api;
    private GitHubPullRequestLander lander;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        lander = new GitHubPullRequestLander(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper()));
        RequirementsJson.none(api);
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private LandState read() {
        return lander.readForReview(new ReviewRead(new RepoRef("TEST-owner", "TEST-repo"), 42, RollupJson.HEAD,
                CheckScope.REQUIRED)).pullRequest();
    }

    private void answer(String json) {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(json)));
    }

    /** The wait must hear that the pull request ended, whatever can still be read of its checks and its branch. */
    @ParameterizedTest
    @ValueSource(strings = {"MERGED", "CLOSED"})
    void anEndedPullRequestIsReadWithoutItsChecksAndRequirements(String state) {
        RequirementsJson.rules(api, "main", "{\"type\":\"workflows\"}");
        String ended = "\"state\":\"" + state + "\",\"merged\":" + state.equals("MERGED");
        answer(RollupJson.lastPage("main", GREEN_BUILD).replace("\"state\":\"OPEN\",\"merged\":false", ended));
        assertEquals(state.toLowerCase(Locale.ROOT), read().state());
        assertEquals(Checks.NOT_CODE, read().checks().state(), "checks that nobody read are never green");
        api.stubFor(get(urlPathEqualTo(RequirementsJson.BRANCH + "main")).willReturn(status(404)));
        assertEquals(state.equals("MERGED"), read().merged());
    }

    /** GitHub answered "merged" and could not give the checks: the answer about the pull request still counts. */
    @Test
    void anErrorOfTheChecksDoesNotHideThatThePullRequestEnded() {
        String merged = RollupJson.noRollup("main").replace("\"state\":\"OPEN\",\"merged\":false",
                "\"state\":\"MERGED\",\"merged\":true");
        answer(withError(merged, "\"object\",\"statusCheckRollup\""));
        assertTrue(read().merged());
        answer(withError(merged, "\"pullRequest\",\"mergeable\""));
        assertThrows(GitHubApiException.class, this::read, "an error of the pull request itself fails the read");
        answer(withError(RollupJson.noRollup("main"), "\"object\",\"statusCheckRollup\""));
        assertThrows(GitHubApiException.class, this::read, "an open one needs its checks");
    }

    private static String withError(String answer, String place) {
        return "{\"errors\":[{\"type\":\"SERVICE_UNAVAILABLE\",\"path\":[\"repository\"," + place + "]}],"
                + answer.substring(1);
    }

    /** The control: for an open pull request the same branch fails the read. */
    @Test
    void anOpenPullRequestStillNeedsItsRequirements() {
        RequirementsJson.rules(api, "main", "{\"type\":\"workflows\"}");
        answer(RollupJson.lastPage("main", GREEN_BUILD));
        assertThrows(GitHubRequiredContexts.Unreadable.class, this::read);
    }
}
