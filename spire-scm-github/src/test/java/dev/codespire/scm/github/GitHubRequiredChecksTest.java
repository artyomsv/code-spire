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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The checks a review counts with the target branch's requirements read apart from the rollup
 * (artyomsv/code-spire#627): a required check that never reported is pending in both scopes and named, and "All checks"
 * counts the optional ones too.
 */
class GitHubRequiredChecksTest {

    private static final String KUBERNETES = "kubernetes arm";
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

    private ReviewChecks read(CheckScope scope) {
        return lander.readForReview(new ReviewRead(repo, 42, RollupJson.HEAD, scope));
    }

    /** The incident: a green required check released the review while a required job had not reported yet. */
    @Test
    void aRequiredCheckThatNeverReportedIsPendingAndNamed() {
        rollup(RollupJson.run("fast tests", "SUCCESS").json());
        RequirementsJson.rule(api, "main", "fast tests", KUBERNETES);
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PENDING, 1, 2, List.of()), read.pullRequest().checks());
        assertEquals(List.of(KUBERNETES), read.missing());
        assertEquals(CheckScope.REQUIRED, read.counted());
    }

    @Test
    void anEmptyRollupWithARequiredCheckIsPendingNotACheckFreeHead() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.noRollup("main"))));
        RequirementsJson.rule(api, "main", KUBERNETES);
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PENDING, 0, 1, List.of()), read.pullRequest().checks());
        assertEquals(List.of(KUBERNETES), read.missing());
    }

    @Test
    void aCheckFreeHeadOnABranchThatRequiresNothingCountsNone() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.noRollup("main"))));
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PASSED, 0, 0, List.of()), read.pullRequest().checks());
        assertEquals(List.of(), read.missing());
        assertEquals(CheckScope.ALL, read.counted()); // nothing required: every check, of which there are none
    }

    /** Once it reports, the required check is counted as itself: never once as missing and once as reported. */
    @Test
    void aLateReportIsCountedOnce() {
        rollup(RollupJson.run("fast tests", "SUCCESS").json(), RollupJson.run(KUBERNETES, "SUCCESS").json());
        RequirementsJson.rule(api, "main", "fast tests", KUBERNETES);
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PASSED, 2, 2, List.of()), read.pullRequest().checks());
        assertEquals(List.of(), read.missing());
    }

    @Test
    void requiredCountsTheRequiredChecksAndAllCountsTheOptionalOneToo() {
        rollup(RollupJson.run("fast tests", "SUCCESS").json(), RollupJson.run("CodeQL", null).optional().json());
        RequirementsJson.rule(api, "main", "fast tests");
        ReviewChecks required = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), required.pullRequest().checks());
        ReviewChecks all = read(CheckScope.ALL);
        assertEquals(new CheckSummary(Checks.PENDING, 1, 2, List.of()), all.pullRequest().checks());
        assertEquals(CheckScope.ALL, all.counted());
    }

    /** "All checks" still waits for a required check that has not reported: it is not in the rollup either. */
    @Test
    void allCountsAMissingRequiredCheckToo() {
        rollup(RollupJson.run("fast tests", "SUCCESS").optional().json());
        RequirementsJson.rule(api, "main", KUBERNETES);
        ReviewChecks all = read(CheckScope.ALL);
        assertEquals(new CheckSummary(Checks.PENDING, 1, 2, List.of()), all.pullRequest().checks());
        assertEquals(List.of(KUBERNETES), all.missing());
    }

    /** A check of the right name from another app than the rule pins does not meet the requirement. */
    @Test
    void aCheckFromAnotherAppThanThePinnedOneDoesNotMeetTheRequirement() {
        rollup(RollupJson.run("fast tests", "SUCCESS").optional().json()); // its app is 15368
        RequirementsJson.pinnedRule(api, "main", new GitHubRequiredContexts.Required("fast tests", 999L));
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PENDING, 0, 1, List.of()), read.pullRequest().checks());
        assertEquals(List.of("fast tests"), read.missing());
    }

    @Test
    void aCheckFromThePinnedAppMeetsTheRequirement() {
        rollup(RollupJson.run("fast tests", "SUCCESS").optional().json());
        RequirementsJson.pinnedRule(api, "main", new GitHubRequiredContexts.Required("fast tests", 15368L));
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), read.pullRequest().checks());
        assertEquals(CheckScope.REQUIRED, read.counted());
    }

    /** GitHub's own flag on a check stays: a required check the branch's rules do not name is still counted. */
    @Test
    void gitHubsRequiredFlagStillCounts() {
        rollup(RollupJson.run("required workflow", "FAILURE").json(), RollupJson.run("lint", "SUCCESS").optional().json());
        RequirementsJson.rule(api, "main", "lint");
        CheckSummary counted = read(CheckScope.REQUIRED).pullRequest().checks();
        assertEquals(Checks.FAILED, counted.state());
        assertEquals(2, counted.total());
    }

    @Test
    void classicProtectionRequiresItsContexts() {
        rollup(RollupJson.run("fast tests", "SUCCESS").optional().json());
        RequirementsJson.protection(api, "main", "{\"enforcement_level\":\"everyone\",\"contexts\":[\"ci\"],"
                + "\"checks\":[{\"context\":\"ci\",\"app_id\":null}]}");
        ReviewChecks read = read(CheckScope.REQUIRED);
        assertEquals(List.of("ci"), read.missing());
        assertEquals(new CheckSummary(Checks.PENDING, 0, 1, List.of()), read.pullRequest().checks());
    }

    @Test
    void classicProtectionWithEnforcementOffRequiresNothing() {
        rollup(RollupJson.run("fast tests", "SUCCESS").optional().json());
        RequirementsJson.protection(api, "main", "{\"enforcement_level\":\"off\",\"contexts\":[\"ci\"]}");
        assertEquals(List.of(), read(CheckScope.REQUIRED).missing());
    }

    /** A protected branch whose protection is not in the answer says nothing either way: never "nothing required". */
    @Test
    void aProtectedBranchWithNoProtectionInTheAnswerIsUnreadable() {
        rollup(RollupJson.run("fast tests", "SUCCESS").optional().json());
        api.stubFor(get(urlPathEqualTo(RequirementsJson.BRANCH + "main")).willReturn(okJson("{\"protected\":true}")));
        assertThrows(GitHubRequiredContexts.Unreadable.class, () -> read(CheckScope.REQUIRED));
    }

    /** A failed lookup fails the read; it never falls back to every check, as a refused rollup query does. */
    @Test
    void aFailedRequirementsLookupFailsTheReadWithTheForgesReason() {
        rollup(RollupJson.run("fast tests", "SUCCESS").json());
        api.stubFor(get(urlPathMatching(RequirementsJson.RULES + ".*")).willReturn(aResponse().withStatus(403)));
        GitHubRequiredContexts.Unreadable failure = assertThrows(GitHubRequiredContexts.Unreadable.class,
                () -> read(CheckScope.REQUIRED));
        assertEquals(403, ((GitHubApiException) failure.getCause()).status());
        api.verify(0, getRequestedFor(urlPathEqualTo(RequirementsJson.REPO + "/pulls/42")));
    }

    /** The requirements of the branch the same answer names, a slash in it included. */
    @Test
    void theRequirementsAreThoseOfTheTargetBranchTheAnswerNames() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(RollupJson.lastPage("release/1.0",
                RollupJson.run("fast tests", "SUCCESS").json()))));
        RequirementsJson.rules(api, "release%2F1.0", RequirementsJson.ruleJson("{\"context\":\"" + KUBERNETES + "\"}"));
        assertEquals(List.of(KUBERNETES), read(CheckScope.REQUIRED).missing());
    }
}
