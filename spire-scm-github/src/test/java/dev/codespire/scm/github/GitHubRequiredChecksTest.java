package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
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

import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pull request with the checks GitHub marks required for it, against a WireMock GraphQL endpoint (the review waits
 * for required checks, 2026-12-13). What a rollup says wrong is in {@link GitHubRequiredChecksFaultsTest}.
 */
class GitHubRequiredChecksTest {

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

    private void rollup(String... nodes) {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.lastPage("main", nodes))));
    }

    private CheckSummary required() {
        return lander.readRequired(repo, 42, RollupJson.HEAD).checks();
    }

    @Test
    void aRequiredGreenCheckPassesWhileANotRequiredOneIsStuckQueued() {
        rollup(RollupJson.run("build", "SUCCESS").json(), RollupJson.run("Semgrep OSS", null).optional().json());
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), required());
        api.verify(1, postRequestedFor(urlEqualTo("/graphql"))
                .withRequestBody(matchingJsonPath("$.variables.number", equalTo("42")))
                .withRequestBody(matchingJsonPath("$.variables.oid", equalTo(RollupJson.HEAD))));
        api.verify(0, getRequestedFor(anyUrl())); // no annotation, workflow or pull request read can fail the wait
    }

    /** One answer carries the state, the target branch and the checks, so they always belong together. */
    @Test
    void thePullRequestStateComesWithItsRequiredChecks() {
        rollup(RollupJson.run("build", "SUCCESS").json());
        LandState state = lander.readRequired(repo, 42, RollupJson.HEAD);
        assertEquals("open", state.state());
        assertEquals(RollupJson.HEAD, state.headSha());
        assertEquals("main", state.baseBranch());
    }

    /** Both kinds of check must ask GitHub: a stub answers isRequired whether or not the query selects it. */
    @Test
    void theQueryAsksWhetherEachKindOfCheckIsRequired() throws Exception {
        rollup(RollupJson.run("build", "SUCCESS").json());
        required();
        JsonNode sent = new ObjectMapper().readTree(
                api.findAll(postRequestedFor(urlEqualTo("/graphql"))).getFirst().getBodyAsString());
        String query = sent.path("query").asText().replaceAll("\\s+", " ");
        String asked = "isRequired(pullRequestNumber: $number)";
        String runs = query.substring(query.indexOf("... on CheckRun"), query.indexOf("... on StatusContext"));
        String statuses = query.substring(query.indexOf("... on StatusContext"));
        assertTrue(runs.contains(asked), runs);
        assertTrue(statuses.contains(asked), statuses);
    }

    @Test
    void nothingMarkedRequiredIsNullSoEveryCheckCounts() {
        rollup(RollupJson.run("build", "SUCCESS").optional().json());
        assertNull(lander.readRequired(repo, 42, RollupJson.HEAD));
    }

    @Test
    void aHeadWithNoChecksAtAllIsNull() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.noRollup("main"))));
        assertNull(lander.readRequired(repo, 42, RollupJson.HEAD));
    }

    @Test
    void aRequiredCheckStillRunningIsPending() {
        rollup(RollupJson.run("build", null).json(), RollupJson.run("lint", "FAILURE").optional().json());
        assertEquals(new CheckSummary(Checks.PENDING, 0, 1, List.of()), required());
    }

    @Test
    void anExpectedRequiredStatusIsPending() {
        rollup(RollupJson.status("ci/legacy", "EXPECTED"));
        assertEquals(Checks.PENDING, required().state());
    }

    @Test
    void aRequiredFailureIsFailed() {
        rollup(RollupJson.run("build", "FAILURE").json(), RollupJson.status("ci/legacy", "SUCCESS"));
        CheckSummary required = required();
        assertEquals(Checks.FAILED, required.state());
        assertEquals("build", required.failed().getFirst().name());
    }

    /** The rollup lists a cancelled run beside the newer run that replaced it (stukans/monorepo#1912). */
    @Test
    void aCancelledRequiredRunANewerOneReplacedIsNotCounted() {
        rollup(RollupJson.run("build", "CANCELLED").ids(1, 10).json(), RollupJson.run("build", "SUCCESS").ids(2, 20).json());
        workflows(7, 7);
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), required());
    }

    /** Two workflows may each have a required {@code build}: one never replaces the other. */
    @Test
    void aCancelledRequiredRunOfAnotherWorkflowStillCounts() {
        rollup(RollupJson.run("build", "CANCELLED").ids(1, 10).json(), RollupJson.run("build", "SUCCESS").ids(2, 20).json());
        workflows(7, 8);
        assertEquals(Checks.NOT_CODE, required().state());
    }

    /** The workflow of suite 10 and of suite 20. */
    private void workflows(long first, long second) {
        api.stubFor(get(urlPathEqualTo("/repos/TEST-owner/TEST-repo/actions/runs")).willReturn(okJson(
                "{\"workflow_runs\":[{\"check_suite_id\":10,\"workflow_id\":" + first + "},"
                        + "{\"check_suite_id\":20,\"workflow_id\":" + second + "}]}")));
    }

    @Test
    void aTokenWithoutGraphQlAccessCountsEveryCheckAsBefore() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(status(403)));
        assertNull(lander.readRequired(repo, 42, RollupJson.HEAD));
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(status(502)));
        assertThrows(GitHubApiException.class, this::required);
    }
}
