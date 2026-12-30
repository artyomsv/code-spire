package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.ReviewRead;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Whether a waiting pull request conflicts with its base, by GraphQL and by REST (artyomsv/code-spire#664). */
class GitHubReviewConflictTest {

    private static final String BASE = "/repos/TEST-owner/TEST-repo";
    /** What GitHub keeps as the pull request's base since its last push. */
    private static final String STALE = "c".repeat(40);
    private static final String TIP = "d".repeat(40);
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

    private void graphQl(String mergeable) {
        String answer = RollupJson.noRollup("main").replace("\"merged\":false", "\"merged\":false,\"mergeable\":\"" + mergeable
                + "\",\"baseRef\":{\"target\":{\"oid\":\"" + TIP + "\"}}");
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(answer)));
    }

    @Test
    void aConflictIsDirtyAtTheBaseBranchsCommitOfNow() {
        graphQl("CONFLICTING");
        LandState read = read();
        assertEquals("dirty", read.mergeableState());
        assertEquals(false, read.mergeable());
        assertEquals(TIP, read.baseSha());
    }

    @Test
    void aMergeablePullRequestIsNotDirty() {
        graphQl("MERGEABLE");
        LandState read = read();
        assertNull(read.mergeableState());
        assertEquals(true, read.mergeable());
    }

    @Test
    void anAnswerGitHubHasNotWorkedOutIsUnknown() {
        graphQl("UNKNOWN");
        LandState read = read();
        assertNull(read.mergeable());
        assertNull(read.mergeableState());
    }

    /** A deleted base branch has no commit of now, and the kept one is not what a repair may merge. */
    @Test
    void aConflictWithoutItsBranchHasNoCommitToMerge() {
        String answer = RollupJson.noRollup("main").replace("\"merged\":false", "\"merged\":false,\"mergeable\":\"CONFLICTING\",\"baseRef\":null");
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(answer)));
        LandState read = read();
        assertEquals("dirty", read.mergeableState());
        assertEquals("", read.baseSha());
    }

    @Test
    void theRestFallbackHasNoCommitToMergeWithoutTheBranch() {
        rest("dirty");
        api.stubFor(get(urlPathEqualTo(BASE + "/git/ref/heads/main")).willReturn(aResponse().withStatus(404)));
        LandState read = read();
        assertEquals("dirty", read.mergeableState());
        assertEquals("", read.baseSha());
    }

    @Test
    void theRestFallbackReadsTheBranchOfAConflictingPullRequest() {
        rest("dirty");
        api.stubFor(get(urlPathEqualTo(BASE + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + TIP + "\"}}")));
        LandState read = read();
        assertEquals("dirty", read.mergeableState());
        assertEquals(TIP, read.baseSha());
    }

    @Test
    void theRestFallbackAsksForNoBranchWithoutAConflict() {
        rest("blocked");
        assertEquals(STALE, read().baseSha());
        api.verify(0, getRequestedFor(urlPathEqualTo(BASE + "/git/ref/heads/main")));
    }

    @Test
    void cleanStatusUsesOnlyTheLiveGraphQlTarget() {
        String status = RollupJson.status("external", "FAILURE").replace("\"isRequired\"", "\"description\":\"TEST failure\",\"isRequired\"");
        String answer = RollupJson.lastPage("main", status).replace("\"merged\":false",
                "\"merged\":false,\"mergeable\":\"MERGEABLE\",\"baseRef\":null");
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(answer)));
        assertEquals("", read().baseSha());
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(answer.replace("\"baseRef\":null",
                "\"baseRef\":{\"target\":{\"oid\":\"" + TIP + "\"}}"))));
        assertCleanPin(read(), TIP);
    }

    @Test
    void bothRestReadsRefreshACleanStatusAfterCountingIt() {
        rest("clean");
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/status")).willReturn(okJson("""
                {"total_count":1,"statuses":[{"context":"external","state":"failure","description":"TEST failure"}]}
                """)));
        String ref = BASE + "/git/ref/heads/main";
        api.stubFor(get(urlPathEqualTo(ref)).willReturn(okJson("{\"object\":{\"sha\":\"" + TIP + "\"}}")));
        assertCleanPin(read(), TIP);
        assertCleanPin(lander.read(repo, 42), TIP);
        api.stubFor(get(urlPathEqualTo(ref)).willReturn(aResponse().withStatus(404)));
        assertCleanPin(read(), "");
        assertCleanPin(lander.read(repo, 42), "");
        RequirementsJson.rule(api, "main", "required-only");
        assertEquals(STALE, read().baseSha());
        api.verify(4, getRequestedFor(urlPathEqualTo(ref)));
    }

    @Test
    void aLastingBaseRefRefusalReachesTheChecksReader() {
        rest("dirty");
        api.stubFor(get(urlPathEqualTo(BASE + "/git/ref/heads/main")).willReturn(aResponse().withStatus(403)));
        assertEquals(403, assertThrows(GitHubApiException.class, this::read).status());
    }

    @Test
    void aRateLimitedBaseRefLeavesTheRepairUnpinned() {
        rest("dirty");
        api.stubFor(get(urlPathEqualTo(BASE + "/git/ref/heads/main")).willReturn(aResponse().withStatus(429)));
        assertEquals("", read().baseSha());
    }

    private static void assertCleanPin(LandState state, String tip) {
        assertEquals(RollupJson.HEAD, state.headSha());
        assertEquals(true, state.mergeable());
        assertEquals("main", state.baseBranch());
        assertEquals(tip, state.baseSha());
        assertEquals(true, state.checks().failed().getFirst().describedStatus());
    }

    private void rest(String state) {
        api.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson("{\"errors\":[{\"type\":\"FORBIDDEN\"}]}")));
        api.stubFor(get(urlPathEqualTo(BASE + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\","
                + "\"merged\":false,\"mergeable\":" + "clean".equals(state) + ",\"mergeable_state\":\"" + state + "\",\"head\":{\"sha\":\"" + RollupJson.HEAD
                + "\"},\"base\":{\"ref\":\"main\",\"sha\":\"" + STALE + "\"}}")));
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/status"))
                .willReturn(okJson("{\"total_count\":0,\"statuses\":[]}")));
        api.stubFor(get(urlPathEqualTo(BASE + "/commits/" + RollupJson.HEAD + "/check-runs"))
                .willReturn(okJson("{\"check_runs\":[]}")));
    }
}
