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

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The head's checks GitHub marks required for the pull request ({@code isRequired} in the status rollup), against a
 * WireMock GraphQL endpoint (the review waits for required checks, 2026-12-13).
 */
class GitHubRequiredChecksTest {

    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
    private final String head = "b".repeat(40);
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

    private static String run(String name, String status, String conclusion, boolean required) {
        return "{\"__typename\":\"CheckRun\",\"name\":\"" + name + "\",\"status\":\"" + status + "\",\"conclusion\":"
                + (conclusion == null ? "null" : "\"" + conclusion + "\"") + ",\"isRequired\":" + required + "}";
    }

    private static String status(String context, String state, boolean required) {
        return "{\"__typename\":\"StatusContext\",\"context\":\"" + context + "\",\"state\":\"" + state
                + "\",\"isRequired\":" + required + "}";
    }

    private static String page(boolean hasNext, String cursor, String... nodes) {
        return "{\"data\":{\"repository\":{\"object\":{\"statusCheckRollup\":{\"contexts\":{\"pageInfo\":"
                + "{\"hasNextPage\":" + hasNext + ",\"endCursor\":\"" + cursor + "\"},\"nodes\":["
                + String.join(",", nodes) + "]}}}}}}";
    }

    private void rollup(String... nodes) {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(page(false, "end", nodes))));
    }

    private CheckSummary required() {
        return lander.requiredChecks(repo, 42, head);
    }

    @Test
    void aRequiredGreenCheckPassesWhileANotRequiredOneIsStuckQueued() {
        rollup(run("build", "COMPLETED", "SUCCESS", true), run("Semgrep OSS", "QUEUED", null, false));
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), required());
        api.verify(1, com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(urlEqualTo("/graphql"))
                .withRequestBody(matchingJsonPath("$.variables.number", equalTo("42")))
                .withRequestBody(matchingJsonPath("$.variables.oid", equalTo(head))));
    }

    @Test
    void nothingMarkedRequiredIsNullSoEveryCheckCounts() {
        rollup(run("build", "COMPLETED", "SUCCESS", false));
        assertNull(required());
    }

    @Test
    void aRequiredCheckStillRunningIsPending() {
        rollup(run("build", "IN_PROGRESS", null, true), run("lint", "COMPLETED", "FAILURE", false));
        CheckSummary required = required();
        assertEquals(Checks.PENDING, required.state());
        assertEquals(0, required.done());
        assertEquals(1, required.total());
    }

    @Test
    void anExpectedRequiredStatusIsPending() {
        rollup(status("ci/legacy", "EXPECTED", true));
        assertEquals(Checks.PENDING, required().state());
    }

    @Test
    void aRequiredFailureIsFailed() {
        rollup(run("build", "COMPLETED", "FAILURE", true), status("ci/legacy", "SUCCESS", true));
        CheckSummary required = required();
        assertEquals(Checks.FAILED, required.state());
        assertEquals("build", required.failed().getFirst().name());
    }

    @Test
    void theRollupIsReadPageByPage() {
        api.stubFor(post(urlEqualTo("/graphql")).atPriority(2)
                .willReturn(okJson(page(true, "TEST-cursor", run("build", "COMPLETED", "SUCCESS", true)))));
        api.stubFor(post(urlEqualTo("/graphql")).atPriority(1)
                .withRequestBody(matchingJsonPath("$.variables.after", equalTo("TEST-cursor")))
                .willReturn(okJson(page(false, "end", run("deploy", "QUEUED", null, true)))));
        CheckSummary required = required();
        assertEquals(Checks.PENDING, required.state());
        assertEquals(2, required.total());
    }

    @Test
    void aRefusedGraphQlReadCountsEveryCheckAsBefore() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(
                "{\"errors\":[{\"type\":\"FORBIDDEN\",\"message\":\"TEST resource not accessible\"}]}")));
        assertNull(required());
    }

    @Test
    void aRateLimitedGraphQlReadFailsToBeReadAgain() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(
                "{\"errors\":[{\"type\":\"RATE_LIMITED\",\"message\":\"TEST slow down\"}]}")));
        assertThrows(GitHubApiException.class, this::required);
    }

    @Test
    void theStateReadMakesNoCheckRead() {
        api.stubFor(get(urlEqualTo("/repos/TEST-owner/TEST-repo/pulls/42")).willReturn(okJson("{\"number\":42,"
                + "\"state\":\"open\",\"merged\":false,\"head\":{\"sha\":\"" + head + "\",\"ref\":\"TEST-branch\"},"
                + "\"base\":{\"sha\":\"" + "c".repeat(40) + "\",\"ref\":\"main\"}}")));
        LandState state = lander.readState(repo, 42);
        assertEquals(head, state.headSha());
        assertNull(state.checks());
        api.verify(0, getRequestedFor(urlPathMatching(".*/(status|check-runs).*")));
        assertTrue(api.findAll(getRequestedFor(urlPathMatching(".*/annotations"))).isEmpty());
    }
}
