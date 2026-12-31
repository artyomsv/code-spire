package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.port.PullRequestLander.ReviewRead;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.scm.github.GitHubRequiredContexts.Required;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The REST read a refused rollup query falls back to reads the branch's requirements too: a green REST read never
 * starts a review before a required check reports (review of PR artyomsv/code-spire#630).
 */
class GitHubReviewFallbackTest {

    private static final String BASE = "/repos/TEST-owner/TEST-repo";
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
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson("{\"errors\":[{\"type\":\"FORBIDDEN\"}]}")));
        api.stubFor(get(urlPathEqualTo(BASE + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\","
                + "\"merged\":false,\"mergeable_state\":\"clean\",\"head\":{\"sha\":\"" + RollupJson.HEAD + "\"},\"base\":{\"ref\":\"main\"}}")));
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/status"))
                .willReturn(okJson("{\"total_count\":0,\"statuses\":[]}")));
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/check-runs")).willReturn(okJson(
                "{\"check_runs\":[{\"id\":1,\"name\":\"lint\",\"status\":\"completed\",\"conclusion\":\"success\","
                        + "\"app\":{\"id\":15368,\"slug\":\"github-actions\"}}]}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private ReviewChecks read(CheckScope scope) {
        return lander.readForReview(new ReviewRead(repo, 42, RollupJson.HEAD, scope));
    }

    @Test
    void aRequiredCheckThatHasNotReportedIsPendingAndNamed() {
        RequirementsJson.rule(api, "main", "integration");
        ReviewChecks all = read(CheckScope.ALL);
        assertEquals(new CheckSummary(Checks.PENDING, 1, 2, List.of()), all.pullRequest().checks());
        assertEquals(List.of("integration"), all.missing());
        ReviewChecks required = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PENDING, 0, 1, List.of()), required.pullRequest().checks());
        assertEquals(CheckScope.REQUIRED, required.counted());
    }

    @Test
    void aRunOfThePinnedAppMeetsItsRequirement() {
        RequirementsJson.pinnedRule(api, "main", new Required("lint", 15368L));
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), read.pullRequest().checks());
        assertEquals(List.of(), read.missing());
    }

    @Test
    void aBranchThatRequiresNothingCountsEveryCheck() {
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), read.pullRequest().checks());
        assertEquals(CheckScope.ALL, read.counted());
    }

    @Test
    void landAndReviewKeepTheStatusBesideTheSuccessfulRunOfItsName() {
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/status")).willReturn(okJson("""
                {"total_count":1,"statuses":[{"context":"lint","state":"failure","description":"Check the release notes"}]}
                """)));
        RequirementsJson.rule(api, "main", "lint");
        api.stubFor(get(urlPathEqualTo(BASE + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + "d".repeat(40) + "\"}}")));
        CheckSummary land = lander.read(repo, 42).checks();
        assertEquals(Checks.FAILED, land.state());
        assertEquals(2, land.total());
        assertEquals(1, land.failed().size());
        assertTrue(land.failed().getFirst().commitStatus());
        assertEquals("Check the release notes", land.failed().getFirst().title());
        assertEquals(land, read(CheckScope.REQUIRED).pullRequest().checks());
    }

    @Test
    void onlyAllCountsAnOptionalStatusWithoutADescription() {
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/status")).willReturn(okJson("""
                {"total_count":1,"statuses":[{"context":"external","state":"failure","description":null}]}
                """)));
        RequirementsJson.rule(api, "main", "lint");
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), read(CheckScope.REQUIRED).pullRequest().checks());
        CheckSummary all = read(CheckScope.ALL).pullRequest().checks();
        assertEquals(Checks.FAILED, all.state());
        assertTrue(all.failed().getFirst().commitStatus());
        assertEquals("", all.failed().getFirst().title());
    }

    /** A REST status names no app and carries no flag: under a pin on its name, nothing says it is the pinned one. */
    @Test
    void aStatusUnderAPinIsUnreadable() {
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/status")).willReturn(okJson(
                "{\"total_count\":1,\"statuses\":[{\"context\":\"external-ci\",\"state\":\"success\"}]}")));
        RequirementsJson.pinnedRule(api, "main", new Required("external-ci", 15368L));
        assertThrows(GitHubRequiredContexts.Unreadable.class, () -> read(CheckScope.ALL));
    }

    /** A merged pull request says so although its branch is gone (artyomsv/code-spire#777). */
    @Test
    void aMergedPullRequestIsReadWithoutItsRequirements() {
        api.stubFor(get(urlPathEqualTo(RequirementsJson.BRANCH + "main")).willReturn(aResponse().withStatus(404)));
        api.stubFor(get(urlPathEqualTo(BASE + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"closed\","
                + "\"merged\":true,\"head\":{\"sha\":\"" + RollupJson.HEAD + "\"},\"base\":{\"ref\":\"main\"}}")));
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(true, read.pullRequest().merged());
        assertEquals(Checks.NOT_CODE, read.pullRequest().checks().state());
    }

    /** Without "merged" a merge would look like a close, and an ended pull request like an open one. */
    @Test
    void anAnswerWithoutMergedFailsTheRead() {
        api.stubFor(get(urlPathEqualTo(BASE + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"closed\","
                + "\"head\":{\"sha\":\"" + RollupJson.HEAD + "\"},\"base\":{\"ref\":\"main\"}}")));
        assertThrows(IllegalStateException.class, () -> read(CheckScope.REQUIRED));
    }

    /** A failed lookup fails the fallback too; it never means "nothing required". */
    @Test
    void aFailedRequirementsLookupFailsTheRead() {
        api.stubFor(get(urlPathEqualTo(RequirementsJson.RULES + "main")).willReturn(aResponse().withStatus(403)));
        assertThrows(GitHubRequiredContexts.Unreadable.class, () -> read(CheckScope.REQUIRED));
    }
}
