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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The checks a base branch requires, and the summary over them, against a WireMock GitHub (2026-12-13). */
class GitHubRequiredChecksTest {

    private static final String REPO = "/repos/TEST-owner/TEST-repo";
    private static final String RULES = REPO + "/rules/branches/release/1?per_page=100&page=1";
    private static final String BRANCH = REPO + "/branches/release/1";
    private static final long ACTIONS = 15368;
    private static final long SCANNING = 57789;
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
        api.stubFor(get(urlEqualTo(REPO + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\","
                + "\"merged\":false,\"mergeable\":null,\"mergeable_state\":\"blocked\",\"head\":{\"sha\":\"" + head
                + "\",\"ref\":\"TEST-branch\"},\"base\":{\"sha\":\"" + "c".repeat(40) + "\",\"ref\":\"release/1\"}}")));
        statuses(0, "[]");
        runs("[" + run("build", "completed", "success", ACTIONS) + "," + run("Semgrep OSS", "queued", null, SCANNING)
                + "]");
        api.stubFor(get(urlEqualTo(BRANCH)).willReturn(aResponse().withStatus(404)));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private void statuses(int totalCount, String rows) {
        api.stubFor(get(urlEqualTo(REPO + "/commits/" + head + "/status?per_page=100"))
                .willReturn(okJson("{\"total_count\":" + totalCount + ",\"statuses\":" + rows + "}")));
    }

    private void runs(String rows) {
        api.stubFor(get(urlEqualTo(REPO + "/commits/" + head + "/check-runs?filter=latest&per_page=100&page=1"))
                .willReturn(okJson("{\"check_runs\":" + rows + "}")));
    }

    private static String run(String name, String status, String conclusion, long app) {
        return "{\"id\":" + name.length() + ",\"name\":\"" + name + "\",\"status\":\"" + status + "\",\"conclusion\":"
                + (conclusion == null ? "null" : "\"" + conclusion + "\"") + ",\"app\":{\"id\":" + app + "}}";
    }

    private void rulesRequire(String checks) {
        api.stubFor(get(urlEqualTo(RULES)).willReturn(okJson("[{\"type\":\"required_status_checks\",\"parameters\":"
                + "{\"required_status_checks\":" + checks + "}}]")));
    }

    private CheckSummary required() {
        LandState state = lander.read(repo, 42);
        return lander.requiredChecks(repo, state.baseBranch(), state.headSha());
    }

    @Test
    void aRequiredGreenCheckPassesWhileANotRequiredOneIsStuckQueued() {
        rulesRequire("[{\"context\":\"build\"}]");
        LandState state = lander.read(repo, 42);
        assertEquals(Checks.PENDING, state.checks().state(), "every check: the stuck one holds");
        CheckSummary required = lander.requiredChecks(repo, state.baseBranch(), state.headSha());
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, java.util.List.of()), required);
        api.verify(1, getRequestedFor(urlPathEqualTo(REPO + "/commits/" + head + "/check-runs")));
    }

    @Test
    void nothingRequiredIsNullSoEveryCheckCounts() {
        api.stubFor(get(urlEqualTo(RULES)).willReturn(okJson("[{\"type\":\"pull_request\",\"parameters\":{}}]")));
        api.stubFor(get(urlEqualTo(BRANCH)).willReturn(okJson("{\"protection\":{\"enabled\":false}}")));
        assertNull(required());
    }

    @Test
    void classicProtectionCountsWithAnyAppMarker() {
        api.stubFor(get(urlEqualTo(RULES)).willReturn(aResponse().withStatus(404)));
        api.stubFor(get(urlEqualTo(BRANCH)).willReturn(okJson("{\"protection\":{\"enabled\":true,"
                + "\"required_status_checks\":{\"enforcement_level\":\"everyone\",\"contexts\":[\"build\"],"
                + "\"checks\":[{\"context\":\"build\",\"app_id\":-1}]}}}")));
        assertEquals(Checks.PASSED, required().state());
    }

    @Test
    void classicProtectionSwitchedOffRequiresNothing() {
        api.stubFor(get(urlEqualTo(RULES)).willReturn(okJson("[]")));
        api.stubFor(get(urlEqualTo(BRANCH)).willReturn(okJson("{\"protection\":{\"enabled\":true,"
                + "\"required_status_checks\":{\"enforcement_level\":\"off\",\"contexts\":[\"build\"]}}}")));
        assertNull(required());
    }

    @Test
    void aRequiredCheckNothingReportedYetIsPending() {
        rulesRequire("[{\"context\":\"build\"},{\"context\":\"deploy-preview\"}]");
        CheckSummary required = required();
        assertEquals(Checks.PENDING, required.state());
        assertEquals(1, required.done());
        assertEquals(2, required.total());
    }

    @Test
    void aRunFromAnotherAppDoesNotSatisfyARequirementNamingAnApp() {
        rulesRequire("[{\"context\":\"build\",\"integration_id\":" + SCANNING + "}]");
        assertEquals(Checks.PENDING, required().state());
    }

    @Test
    void aRequiredCommitStatusMatchesByItsContext() {
        rulesRequire("[{\"context\":\"ci/legacy\",\"integration_id\":" + ACTIONS + "}]");
        statuses(1, "[{\"context\":\"ci/legacy\",\"state\":\"success\"}]");
        assertEquals(Checks.PASSED, required().state());
    }

    @Test
    void aRulesReadRefusedForGoodCountsEveryCheck() {
        api.stubFor(get(urlEqualTo(RULES)).willReturn(aResponse().withStatus(403)));
        assertNull(required());
    }

    @Test
    void aRateLimitedRulesReadFailsTheReadToBeReadAgain() {
        api.stubFor(get(urlEqualTo(RULES)).willReturn(aResponse().withStatus(429)));
        LandState state = lander.read(repo, 42);
        assertThrows(GitHubApiException.class, () -> lander.requiredChecks(repo, state.baseBranch(), head));
    }

    @Test
    void aHeadNotReadToTheEndNeverReadsGreen() {
        rulesRequire("[{\"context\":\"build\"}]");
        statuses(150, "[]"); // more statuses than one read returns
        CheckSummary required = required();
        assertEquals(Checks.NOT_CODE, required.state());
        assertTrue(required.failed().stream().anyMatch(check -> "history_incomplete".equals(check.conclusion())));
    }
}
