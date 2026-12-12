package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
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
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The land read without a cancelled run that a newer run of the same workflow's job replaced (stukans/monorepo#1912):
 * the workflow read, a lasting refusal of it, a fault in it, and no workflow read when nothing was cancelled.
 */
class GitHubLanderSupersededRunsTest {
    private static final String REPO = "/repos/TEST-owner/TEST-repo";
    private final ObjectMapper mapper = new ObjectMapper();
    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
    private final String head = "b".repeat(40);
    private WireMockServer api;
    private GitHubPullRequestLander lander;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        lander = new GitHubPullRequestLander(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), mapper));
        api.stubFor(get(urlEqualTo(REPO + "/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\","
                + "\"merged\":false,\"mergeable\":null,\"mergeable_state\":\"unknown\",\"user\":{\"id\":900111},"
                + "\"head\":{\"sha\":\"" + head + "\",\"ref\":\"TEST-branch\"},"
                + "\"base\":{\"sha\":\"" + "c".repeat(40) + "\",\"ref\":\"main\"}}")));
        api.stubFor(get(urlEqualTo(REPO + "/commits/" + head + "/status?per_page=100"))
                .willReturn(okJson("{\"state\":\"pending\",\"total_count\":0,\"statuses\":[]}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private void runs(ArrayNode rows) {
        api.stubFor(get(urlEqualTo(REPO + "/commits/" + head + "/check-runs?filter=latest&per_page=100&page=1"))
                .willReturn(okJson("{\"total_count\":" + rows.size() + ",\"check_runs\":" + rows + "}")));
    }

    /** One check run: its id, its conclusion and the check suite (one workflow run) it belongs to. */
    private record Run(long id, String conclusion, long suite) {
    }

    private void addRun(ArrayNode rows, Run run) {
        ObjectNode row = rows.addObject().put("id", run.id()).put("name", "TEST-build").put("status", "completed")
                .put("conclusion", run.conclusion());
        row.putObject("output").put("title", "TEST-title").put("summary", "TEST-summary");
        row.putObject("app").put("id", 15368).put("slug", "github-actions");
        row.putObject("check_suite").put("id", run.suite());
    }

    /** A cancelled workflow run's job beside the newer workflow run's passing job. */
    private void supersededRun() {
        ArrayNode rows = mapper.createArrayNode();
        addRun(rows, new Run(900510, "cancelled", 900300));
        addRun(rows, new Run(900520, "success", 900301));
        runs(rows);
    }

    private String workflowRunsPath() {
        return REPO + "/actions/runs?head_sha=" + head + "&per_page=100";
    }

    @Test
    void aCancelledRunReplacedInItsWorkflowIsNotCounted() {
        supersededRun();
        api.stubFor(get(urlEqualTo(workflowRunsPath())).willReturn(okJson("{\"total_count\":2,\"workflow_runs\":["
                + "{\"id\":900600,\"workflow_id\":900400,\"check_suite_id\":900300},"
                + "{\"id\":900601,\"workflow_id\":900400,\"check_suite_id\":900301}]}")));
        LandState state = lander.read(repo, 42);
        assertEquals(Checks.PASSED, state.checks().state());
        assertEquals(1, state.checks().total());
    }

    @Test
    void aRefusedWorkflowReadKeepsACancelledRunRed() {
        supersededRun();
        api.stubFor(get(urlEqualTo(workflowRunsPath())).willReturn(aResponse().withStatus(403)));
        LandState state = lander.read(repo, 42);
        assertEquals(Checks.NOT_CODE, state.checks().state());
        assertEquals(2, state.checks().total());
    }

    @Test
    void aFaultInTheWorkflowReadFailsTheRead() {
        supersededRun();
        api.stubFor(get(urlEqualTo(workflowRunsPath())).willReturn(aResponse().withStatus(502)));
        GitHubApiException failure = assertThrows(GitHubApiException.class, () -> lander.read(repo, 42));
        assertEquals(502, failure.status());
    }

    @Test
    void aRateLimitedWorkflowReadFailsTheRead() {
        supersededRun();
        api.stubFor(get(urlEqualTo(workflowRunsPath()))
                .willReturn(aResponse().withStatus(403).withHeader("x-ratelimit-remaining", "0")));
        assertThrows(GitHubApiException.class, () -> lander.read(repo, 42));
    }

    @Test
    void noCancelledRunReadsNoWorkflows() {
        ArrayNode rows = mapper.createArrayNode();
        addRun(rows, new Run(900501, "success", 900300));
        runs(rows);
        assertEquals(Checks.PASSED, lander.read(repo, 42).checks().state());
        api.verify(0, getRequestedFor(urlPathMatching(REPO + "/actions/runs.*")));
    }
}
