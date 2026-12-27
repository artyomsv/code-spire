package dev.codespire.scm.github;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A check read that is cut short, changes under way or is refused (review of PR artyomsv/code-spire#544). */
class GitHubRollupChecksFaultsTest {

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
        RequirementsJson.none(api);
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private LandState read() {
        return lander.readForReview(new ReviewRead(repo, 42, RollupJson.HEAD, CheckScope.REQUIRED)).pullRequest();
    }

    private void answer(String json) {
        api.stubFor(post(urlEqualTo("/graphql")).atPriority(2).willReturn(okJson(json)));
    }

    private void secondPage(String json) {
        pageAfter("TEST-cursor", json);
    }

    private void pageAfter(String cursor, String json) {
        api.stubFor(post(urlEqualTo("/graphql")).atPriority(1)
                .withRequestBody(matchingJsonPath("$.variables.after", equalTo(cursor))).willReturn(okJson(json)));
    }

    /** The wait must hear that the pull request ended, whatever can still be read of its checks and its branch. */
    @ParameterizedTest
    @ValueSource(strings = {"MERGED", "CLOSED"})
    void anEndedPullRequestIsReadWithoutItsChecksAndRequirements(String state) {
        RequirementsJson.rules(api, "main", "{\"type\":\"workflows\"}");
        String ended = "\"state\":\"" + state + "\",\"merged\":" + state.equals("MERGED");
        answer(RollupJson.lastPage("main", GREEN_BUILD).replace("\"state\":\"OPEN\",\"merged\":false", ended));
        assertEquals(state.toLowerCase(java.util.Locale.ROOT), read().state());
        assertEquals(Checks.NOT_CODE, read().checks().state(), "checks that nobody read are never green");
        api.stubFor(get(urlPathEqualTo(RequirementsJson.BRANCH + "main")).willReturn(status(404)));
        assertEquals(state.equals("MERGED"), read().merged());
    }

    /** The control: for an open pull request the same branch fails the read. */
    @Test
    void anOpenPullRequestStillNeedsItsRequirements() {
        RequirementsJson.rules(api, "main", "{\"type\":\"workflows\"}");
        answer(RollupJson.lastPage("main", GREEN_BUILD));
        assertThrows(GitHubRequiredContexts.Unreadable.class, this::read);
    }

    @Test
    void theSecondPageCounts() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.total(2, RollupJson.lastPage("main", RollupJson.run("deploy", null).json())));
        CheckSummary checks = read().checks();
        assertEquals(Checks.PENDING, checks.state());
        assertEquals(2, checks.total());
    }

    /** Each page is asked for with the cursor of the one before it, so the last page's red check is seen. */
    @Test
    void everyPageIsReadWithTheCursorBeforeIt() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.firstPage("main", RollupJson.run("lint", "SUCCESS").json())
                .replace("TEST-cursor", "TEST-cursor-2"));
        pageAfter("TEST-cursor-2",
                RollupJson.total(3, RollupJson.lastPage("main", RollupJson.run("deploy", "FAILURE").json())));
        CheckSummary checks = read().checks();
        assertEquals(3, checks.total());
        assertEquals("deploy", checks.failed().getFirst().name());
        api.verify(3, postRequestedFor(urlEqualTo("/graphql")));
    }

    /** The lost check could be the red one, so the read fails whichever page lost it. */
    @Test
    void aCheckLostOnAnyPageFailsTheRead() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.total(2, RollupJson.lastPage("main")));
        assertThrows(IllegalStateException.class, this::read);
        answer(RollupJson.firstPage("main"));
        secondPage(RollupJson.total(2, RollupJson.lastPage("main", GREEN_BUILD)));
        assertThrows(IllegalStateException.class, this::read);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"\"", "\" \""})
    void aPageThatDoesNotSayWhereTheNextStartsFailsTheRead(String cursor) {
        answer(RollupJson.firstPage("main", GREEN_BUILD).replace("\"TEST-cursor\"", cursor));
        assertThrows(IllegalStateException.class, this::read);
        api.verify(1, postRequestedFor(urlEqualTo("/graphql")));
    }

    /** The count alone is right here: the repeated green check stands in for one that was never sent. */
    @Test
    void aCheckSentTwiceFailsTheRead() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.total(2, RollupJson.lastPage("main", GREEN_BUILD)));
        assertThrows(IllegalStateException.class, this::read);
    }

    @Test
    void aCursorThatDoesNotMoveFailsTheRead() {
        answer(RollupJson.firstPage("main", GREEN_BUILD));
        secondPage(RollupJson.firstPage("main", RollupJson.run("lint", "SUCCESS").json()));
        assertThrows(IllegalStateException.class, this::read);
        api.verify(2, postRequestedFor(urlEqualTo("/graphql")));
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
        secondPage(RollupJson.total(2, RollupJson.lastPage("release", RollupJson.run("deploy", "SUCCESS").json())));
        assertThrows(IllegalStateException.class, this::read);
    }

    /** GitHub leaves a field null when it cannot give it: guessing one could start a review on red checks. */
    @ParameterizedTest
    @ValueSource(strings = {"\"id\":\"TEST-deploy-1\"", "\"totalCount\":2", "\"hasNextPage\":false", "\"isRequired\":true", "\"conclusion\":\"FAILURE\"",
            "\"status\":\"COMPLETED\"", "\"state\":\"OPEN\"", "\"merged\":false", "\"baseRefName\":\"main\""})
    void aFieldLeftOutFailsTheRead(String field) {
        String whole = RollupJson.lastPage("main", GREEN_BUILD, RollupJson.run("deploy", "FAILURE").json());
        assertTrue(whole.contains(field), "the case must remove something: " + whole);
        String name = field.substring(0, field.indexOf(':'));
        answer(whole.replace(field, name + ":null"));
        assertThrows(IllegalStateException.class, this::read);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"contexts\":null}"})
    void aRollupWithoutItsListIsNotAHeadWithoutChecks(String rollup) {
        answer(RollupJson.noRollup("main").replace("\"statusCheckRollup\":null", "\"statusCheckRollup\":" + rollup));
        assertThrows(IllegalStateException.class, this::read);
    }

    @Test
    void aCommitGitHubCannotFindFailsTheRead() {
        answer(RollupJson.noRollup("main").replace("\"object\":{\"statusCheckRollup\":null}", "\"object\":null"));
        assertThrows(IllegalStateException.class, this::read);
    }

    /** A page with a check of its own that says page {@code number + 1} follows. */
    private static String fullPage(int number) {
        return RollupJson.firstPage("main", RollupJson.run("lint-" + number, "CANCELLED").optional().json())
                .replace("TEST-cursor", "TEST-cursor-" + number);
    }

    /** Ten pages and more to come: what is required is not known yet, so the cancelled runs' workflows are not read. */
    @Test
    void aRollupPastTheCapIsIncomplete() {
        answer(fullPage(1));
        for (int page = 2; page <= GitHubRollupChecks.PAGES; page++) {
            pageAfter("TEST-cursor-" + (page - 1), fullPage(page));
        }
        CheckSummary checks = read().checks();
        assertEquals("history_incomplete", checks.failed().getFirst().conclusion());
        api.verify(GitHubRollupChecks.PAGES, postRequestedFor(urlEqualTo("/graphql")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"FORBIDDEN\"}", "{\"type\":\"INSUFFICIENT_SCOPES\"}",
            "{\"extensions\":{\"code\":\"undefinedField\"}}"})
    void aRefusedQueryCountsEveryCheckByTheRestRead(String error) {
        restHead();
        answer("{\"errors\":[" + error + "]}");
        assertEquals(new CheckSummary(Checks.PASSED, 1, 1, List.of()), read().checks());
    }

    @Test
    void aTokenWithoutGraphQlAccessCountsEveryCheckByTheRestRead() {
        restHead();
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(status(403)));
        assertEquals(1, read().checks().total());
    }

    @Test
    void aForgeFaultIsNotARefusal() {
        restHead();
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(status(502)));
        assertThrows(GitHubApiException.class, this::read);
    }

    /** GitHub sends its secondary rate limit as a 403, which must not read as a missing permission. */
    @Test
    void aRateLimitedReadSaysSo() {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(status(403).withHeader("Retry-After", "60")));
        GitHubApiException limited = assertThrows(GitHubApiException.class, this::read);
        assertEquals("rate limited, HTTP 403", limited.reason());
    }

    /** The message is logged by its callers, so only the type of the error is in it. */
    @Test
    void theAnswersOwnTextStaysOutOfTheException() {
        answer("{\"errors\":[{\"type\":\"NOT_FOUND\",\"message\":\"TEST-secret in the answer\"}]}");
        GitHubApiException fault = assertThrows(GitHubApiException.class, this::read);
        assertTrue(fault.getMessage().contains("GraphQL NOT_FOUND"), fault.getMessage());
        assertFalse(fault.getMessage().contains("TEST-secret"), fault.getMessage());
    }

    /** GitHub's errors are a list; a refusal in any other shape is an answer nobody can rely on. */
    @Test
    void aRefusalThatIsNotInAListIsNotARefusal() {
        restHead();
        answer("{\"errors\":{\"first\":{\"type\":\"FORBIDDEN\"}}}");
        assertThrows(GitHubApiException.class, this::read);
    }

    /** The error that makes the read repeat is the one to show, not a refusal beside it. */
    @Test
    void aFaultBesideARefusalIsTheReasonGiven() {
        answer("{\"errors\":[{\"type\":\"FORBIDDEN\"},{\"type\":\"RESOURCE_LIMITS_EXCEEDED\"}]}");
        GitHubApiException fault = assertThrows(GitHubApiException.class, this::read);
        assertEquals("GraphQL RESOURCE_LIMITS_EXCEEDED", fault.reason());
    }

    /** The pull request and one passing run, as the REST API answers them. */
    private void restHead() {
        String base = "/repos/TEST-owner/TEST-repo";
        api.stubFor(get(urlPathEqualTo(base + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\","
                + "\"merged\":false,\"head\":{\"sha\":\"" + RollupJson.HEAD + "\"},\"base\":{\"ref\":\"main\"}}")));
        api.stubFor(get(urlPathEqualTo(base + "/commits/" + RollupJson.HEAD + "/status"))
                .willReturn(okJson("{\"total_count\":0,\"statuses\":[]}")));
        api.stubFor(get(urlPathEqualTo(base + "/commits/" + RollupJson.HEAD + "/check-runs")).willReturn(okJson(
                "{\"check_runs\":[{\"id\":1,\"name\":\"build\",\"status\":\"completed\",\"conclusion\":\"success\"}]}")));
    }

    /** GitHub answers these with HTTP 200 too: counting every check would let an optional red one skip the review. */
    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"RATE_LIMITED\"}", "{\"type\":\"RESOURCE_LIMITS_EXCEEDED\"}",
            "{\"message\":\"TEST something went wrong\"}", "{\"type\":\"FORBIDDEN\"},{\"message\":\"TEST fault\"}"})
    void aFaultFailsTheReadToBeReadAgain(String errors) {
        answer("{\"errors\":[" + errors + "]}");
        GitHubApiException fault = assertThrows(GitHubApiException.class, this::read);
        assertTrue(fault.reason().matches("GraphQL (error|RATE_LIMITED|RESOURCE_LIMITS_EXCEEDED)"), fault.reason());
    }
}
