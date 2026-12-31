package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.ReviewRead;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pull request with the checks a review waits for, against a WireMock GraphQL endpoint (the review waits for
 * required checks, 2026-12-13). What a rollup says wrong is in {@link GitHubRollupChecksFaultsTest}.
 */
class GitHubRollupChecksTest {

    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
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

    private void rollup(String... nodes) {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.lastPage("main", nodes))));
    }

    private CheckSummary counted() {
        return lander.readForReview(new ReviewRead(repo, 42, RollupJson.HEAD, CheckScope.REQUIRED)).pullRequest().checks();
    }

    /** The failed check brings the handle on its own log, so nobody looks it up by its name. */
    @Test
    void aFailedRunCarriesItsOwnLog() {
        rollup(RollupJson.run("build", "FAILURE").json().replace("\"databaseId\":1,",
                "\"databaseId\":1,\"detailsUrl\":\"https://example.invalid/actions/runs/5/job/77\","),
                RollupJson.status("external-ci", "FAILURE"));
        assertEquals(java.util.Arrays.asList(null, "77"), counted().failed().stream().map(check -> check.logRef()).toList());
        assertEquals(java.util.Arrays.asList(null, "1"), counted().failed().stream().map(check -> check.runRef()).toList());
        api.verify(postRequestedFor(urlEqualTo("/graphql")).withRequestBody(containing("detailsUrl")));
    }

    @Test
    void aRequiredGreenCheckPassesWhileANotRequiredOneIsStuckQueued() {
        rollup(RollupJson.run("build", "SUCCESS").json(), RollupJson.run("Semgrep OSS", null).optional().json());
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), counted());
        api.verify(1, postRequestedFor(urlEqualTo("/graphql"))
                .withRequestBody(matchingJsonPath("$.variables.number", equalTo("42")))
                .withRequestBody(matchingJsonPath("$.variables.oid", equalTo(RollupJson.HEAD))));
        RequirementsJson.onlyRequirementsRead(api); // no annotation, workflow or pull request read can fail the wait
    }

    /** One answer carries the state, the target branch and the checks, so they always belong together. */
    @Test
    void thePullRequestStateComesWithItsRequiredChecks() {
        rollup(RollupJson.run("build", "SUCCESS").json());
        LandState state = lander.readForReview(new ReviewRead(repo, 42, RollupJson.HEAD, CheckScope.REQUIRED)).pullRequest();
        assertEquals("open", state.state());
        assertEquals(RollupJson.HEAD, state.headSha());
        assertEquals("main", state.baseBranch());
    }

    /** Both kinds of check must ask GitHub: a stub answers isRequired whether or not the query selects it. */
    @Test
    void theQueryAsksWhetherEachKindOfCheckIsRequired() throws Exception {
        rollup(RollupJson.run("build", "SUCCESS").json());
        counted();
        JsonNode sent = new ObjectMapper().readTree(
                api.findAll(postRequestedFor(urlEqualTo("/graphql"))).getFirst().getBodyAsString());
        String query = sent.path("query").asText().replaceAll("\\s+", " ");
        String asked = "isRequired(pullRequestNumber: $number)";
        String runs = query.substring(query.indexOf("... on CheckRun"), query.indexOf("... on StatusContext"));
        String statuses = query.substring(query.indexOf("... on StatusContext"));
        assertTrue(runs.contains(asked), runs);
        assertTrue(statuses.contains(asked), statuses);
        assertTrue(statuses.substring(0, statuses.indexOf('}')).contains(" description "), statuses);
    }

    @Test
    void aStatusCountsSeparatelyFromTheGreenRunOfItsNameOnlyInScope() {
        rollup(RollupJson.run("quality", "SUCCESS").json(), """
                {"__typename":"StatusContext","id":"S1","context":"quality","state":"FAILURE",
                 "description":"Check the release notes","isRequired":false}
                """);
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), counted());
        CheckSummary all = lander.readForReview(new ReviewRead(repo, 42, RollupJson.HEAD, CheckScope.ALL))
                .pullRequest().checks();
        assertEquals(Checks.FAILED, all.state());
        assertEquals(2, all.total());
        assertEquals(1, all.failed().size());
        assertTrue(all.failed().getFirst().commitStatus());
        assertEquals("Check the release notes", all.failed().getFirst().title());
    }

    @Test
    void aNullDescriptionLeavesARequiredStatusRedWithoutText() {
        rollup("""
                {"__typename":"StatusContext","id":"S1","context":"quality","state":"FAILURE",
                 "description":null,"isRequired":true}
                """);
        CheckSummary summary = counted();
        assertEquals(Checks.FAILED, summary.state());
        assertTrue(summary.failed().getFirst().commitStatus());
        assertEquals("", summary.failed().getFirst().title());
    }

    /** The same answer holds them all, so a retarget between two reads cannot mix two branches. */
    @Test
    void everyCheckCountsWhenNoneIsMarkedRequired() {
        rollup(RollupJson.run("build", "SUCCESS").optional().json(), RollupJson.run("lint", "FAILURE").optional().json());
        CheckSummary counted = counted();
        assertEquals(Checks.FAILED, counted.state());
        assertEquals(2, counted.total());
        RequirementsJson.onlyRequirementsRead(api);
    }

    @Test
    void aHeadWithNoChecksAtAllCountsNone() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.noRollup("main"))));
        assertEquals(new CheckSummary(Checks.PASSED, 0, 0, List.of()), counted());
    }

    @Test
    void aRequiredCheckStillRunningIsPending() {
        rollup(RollupJson.run("build", null).json(), RollupJson.run("lint", "FAILURE").optional().json());
        assertEquals(new CheckSummary(Checks.PENDING, 0, 1, List.of()), counted());
    }

    @Test
    void anExpectedRequiredStatusIsPending() {
        rollup(RollupJson.status("ci/legacy", "EXPECTED"));
        assertEquals(Checks.PENDING, counted().state());
    }

    @Test
    void aRequiredFailureIsFailed() {
        rollup(RollupJson.run("build", "FAILURE").json(), RollupJson.status("ci/legacy", "SUCCESS"));
        CheckSummary counted = counted();
        assertEquals(Checks.FAILED, counted.state());
        assertEquals("build", counted.failed().getFirst().name());
    }

    /** The rollup lists a cancelled run beside the newer run that replaced it (stukans/monorepo#1912). */
    @Test
    void aCancelledRequiredRunANewerOneReplacedIsNotCounted() {
        rollup(RollupJson.run("build", "CANCELLED").ids(1, 10).json(), RollupJson.run("build", "SUCCESS").ids(2, 20).json());
        workflows(7, 7);
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), counted());
    }

    /** Two workflows may each have a required {@code build}: one never replaces the other. */
    @Test
    void aCancelledRequiredRunOfAnotherWorkflowStillCounts() {
        rollup(RollupJson.run("build", "CANCELLED").ids(1, 10).json(), RollupJson.run("build", "SUCCESS").ids(2, 20).json());
        workflows(7, 8);
        assertEquals(Checks.NOT_CODE, counted().state());
    }

    /** Only the sum of the jobs is required, so the cancelled jobs themselves are not (artyomsv/code-spire#546). */
    @Test
    void aRequiredSumOfCancelledJobsIsPendingUntilItsNewerRunExists() {
        rollup(RollupJson.run("sum", "FAILURE").ids(2, 10).json(),
                RollupJson.run("test", "CANCELLED").ids(1, 10).optional().json());
        api.stubFor(get(urlPathEqualTo("/repos/TEST-owner/TEST-repo/actions/runs")).willReturn(okJson(
                "{\"workflow_runs\":[{\"id\":1,\"check_suite_id\":10,\"workflow_id\":7,\"status\":\"completed\","
                        + "\"conclusion\":\"cancelled\"},{\"id\":2,\"check_suite_id\":20,\"workflow_id\":7,"
                        + "\"status\":\"in_progress\",\"conclusion\":null}]}")));
        assertEquals(new CheckSummary(Checks.PENDING, 0, 1, List.of()), counted());
    }

    /** The workflow of suite 10 and of suite 20. */
    private void workflows(long first, long second) {
        api.stubFor(get(urlPathEqualTo("/repos/TEST-owner/TEST-repo/actions/runs")).willReturn(okJson(
                "{\"workflow_runs\":[{\"check_suite_id\":10,\"workflow_id\":" + first + "},"
                        + "{\"check_suite_id\":20,\"workflow_id\":" + second + "}]}")));
    }

    /** GitHub may leave a run's id or app out: such a run is never taken for the older one of a pair. */
    @Test
    void aCancelledRunWithNoIdIsNotReplacedByAnOlderSuccess() {
        rollup(RollupJson.run("build", "SUCCESS").ids(1, 10).json(),
                RollupJson.run("build", "CANCELLED").ids(2, 20).json().replace("\"databaseId\":2,", "\"databaseId\":null,"));
        workflows(7, 7);
        assertEquals(Checks.NOT_CODE, counted().state());
    }

    @Test
    void runsWhoseAppIsNotNamedNeverReplaceEachOther() {
        String app = ",\"app\":{\"databaseId\":15368,\"slug\":\"github-actions\"}";
        rollup(RollupJson.run("build", "CANCELLED").ids(1, 10).json().replace(app, ",\"app\":null"),
                RollupJson.run("build", "SUCCESS").ids(2, 20).json().replace(app, ",\"app\":null"));
        workflows(7, 7);
        assertEquals(Checks.NOT_CODE, counted().state());
    }

    /** A workflow list GitHub left out is not "no workflow": the read fails and is made again. */
    @Test
    void aWorkflowAnswerWithNoListFailsTheRead() {
        rollup(RollupJson.run("build", "CANCELLED").ids(1, 10).json());
        api.stubFor(get(urlPathEqualTo("/repos/TEST-owner/TEST-repo/actions/runs")).willReturn(okJson("{}")));
        assertThrows(IllegalStateException.class, this::counted);
    }
}
