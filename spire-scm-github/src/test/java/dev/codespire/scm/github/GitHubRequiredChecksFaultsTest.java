package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A required-check read that is cut short, changes under way or is refused (review of PR artyomsv/code-spire#544). */
class GitHubRequiredChecksFaultsTest {

    private static final String GREEN_BUILD = RollupJson.run("build", "SUCCESS").json();
    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
    private WireMockServer api;
    private GitHubPullRequestLander lander;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        lander = new GitHubPullRequestLander(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private LandState read() {
        return lander.readRequired(repo, 42, RollupJson.HEAD);
    }

    private void answer(String json) {
        api.stubFor(post(urlEqualTo("/graphql")).atPriority(2).willReturn(okJson(json)));
    }

    private void secondPage(String json) {
        api.stubFor(post(urlEqualTo("/graphql")).atPriority(1)
                .withRequestBody(matchingJsonPath("$.variables.after", equalTo("TEST-cursor"))).willReturn(okJson(json)));
    }

    @Test
    void theSecondPageCounts() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.lastPage("main", RollupJson.run("deploy", null).json()));
        CheckSummary checks = read().checks();
        assertEquals(Checks.PENDING, checks.state());
        assertEquals(2, checks.total());
    }

    /** The first page said more follows: a page with no checks is a fault, not the end of the list. */
    @Test
    void aMissingSecondPageFailsTheRead() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.noRollup("main"));
        assertThrows(IllegalStateException.class, this::read);
    }

    @Test
    void aTargetBranchChangedBetweenPagesFailsTheRead() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.lastPage("release", GREEN_BUILD));
        assertThrows(IllegalStateException.class, this::read);
    }

    /** Ten pages of optional checks and more to come: what is required is not known yet. */
    @Test
    void aRollupPastTheCapIsIncompleteEvenWithNothingRequiredYet() {
        answer(RollupJson.firstPage("main", RollupJson.run("lint", "SUCCESS").optional().json()));
        CheckSummary checks = read().checks();
        assertEquals(0, checks.total());
        assertEquals("history_incomplete", checks.failed().getFirst().conclusion());
        api.verify(GitHubRequiredChecks.PAGES, postRequestedFor(urlEqualTo("/graphql")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"FORBIDDEN\"}", "{\"type\":\"INSUFFICIENT_SCOPES\"}",
            "{\"extensions\":{\"code\":\"undefinedField\"}}"})
    void aRefusedReadCountsEveryCheckAsBefore(String error) {
        answer("{\"errors\":[" + error + "]}");
        assertNull(read());
    }

    /** GitHub answers these with HTTP 200 too: counting every check would let an optional red one skip the review. */
    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"RATE_LIMITED\"}", "{\"type\":\"RESOURCE_LIMITS_EXCEEDED\"}",
            "{\"message\":\"TEST something went wrong\"}", "{\"type\":\"FORBIDDEN\"},{\"message\":\"TEST fault\"}"})
    void aFaultFailsTheReadToBeReadAgain(String errors) {
        answer("{\"errors\":[" + errors + "]}");
        assertThrows(GitHubApiException.class, this::read);
    }
}
