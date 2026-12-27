package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which base commit a land fix is told to merge (artyomsv/code-spire#694). */
class GitHubLandBaseTest {
    private static final String REPO = "/repos/TEST-owner/TEST-repo";
    private static final String BASE_REF = REPO + "/git/ref/heads/main";
    private static final String HEAD = "b".repeat(40);
    /** GitHub's base.sha is the base as it was at an earlier push, and a merge of that would leave the conflict. */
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
        api.stubFor(get(urlPathEqualTo(REPO + "/commits/" + HEAD + "/status"))
                .willReturn(okJson("{\"state\":\"pending\",\"total_count\":0,\"statuses\":[]}")));
        api.stubFor(get(urlPathEqualTo(REPO + "/commits/" + HEAD + "/check-runs"))
                .willReturn(okJson("{\"total_count\":0,\"check_runs\":[]}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private void pull(String state, String mergeableState) {
        api.stubFor(get(urlEqualTo(REPO + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"" + state
                + "\",\"merged\":false,\"mergeable\":false,\"mergeable_state\":\"" + mergeableState + "\",\"user\":{\"id\":900111},"
                + "\"head\":{\"sha\":\"" + HEAD + "\",\"ref\":\"TEST-head\"},\"base\":{\"sha\":\"" + STALE + "\",\"ref\":\"main\"}}")));
    }

    private void baseBranchIsGone() {
        api.stubFor(get(urlEqualTo(BASE_REF)).willReturn(aResponse().withStatus(404)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dirty", "behind"})
    void aPullRequestThatNeedsABaseMergeNamesTheBaseBranchsCommitOfNow(String mergeableState) {
        pull("open", mergeableState);
        api.stubFor(get(urlEqualTo(BASE_REF)).willReturn(okJson(
                "{\"ref\":\"refs/heads/main\",\"object\":{\"type\":\"commit\",\"sha\":\"" + TIP + "\"}}")));

        assertEquals(TIP, lander.read(repo, 42).baseSha());
    }

    @ParameterizedTest
    @ValueSource(strings = {"dirty", "behind"})
    void aBaseBranchThatIsNotFoundFailsTheRead(String mergeableState) {
        pull("open", mergeableState);
        baseBranchIsGone();

        IllegalStateException unknown = assertThrows(IllegalStateException.class, () -> lander.read(repo, 42));

        assertTrue(unknown.getMessage().contains("no base branch main"), unknown.getMessage());
    }

    /** Land must still learn that the pull request is over, whatever became of its base. */
    @Test
    void aClosedPullRequestIsReadWithoutItsBaseBranch() {
        pull("closed", "dirty");
        baseBranchIsGone();

        LandState state = lander.read(repo, 42);

        assertEquals("closed", state.state());
        assertEquals(STALE, state.baseSha());
    }
}
