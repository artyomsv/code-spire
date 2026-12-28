package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import dev.codespire.contract.port.PullRequestLander.CheckRerun;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.RerunAnswer;
import dev.codespire.contract.port.PullRequestLander.RerunState;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GitHubCheckRerunTest {
    private static final String ACTIONS = "/repos/TEST-owner/TEST-repo/actions/";
    private static final String HEAD = "b".repeat(40);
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

    private static FailedCheck failed(String job, String conclusion) {
        return new FailedCheck("TEST-job-" + job, conclusion, "", "", List.of(), job);
    }

    private void job(String id, String run, String head) {
        api.stubFor(get(urlEqualTo(ACTIONS + "jobs/" + id)).willReturn(okJson(
                "{\"id\":" + id + ",\"run_id\":" + run + ",\"head_sha\":\"" + head + "\"}")));
    }

    private void run(String id, String status) {
        api.stubFor(get(urlEqualTo(ACTIONS + "runs/" + id)).willReturn(okJson("{\"id\":" + id + ",\"status\":\"" + status + "\"}")));
    }

    private void again(String run, int status) {
        api.stubFor(post(urlEqualTo(ACTIONS + "runs/" + run + "/rerun-failed-jobs")).willReturn(aResponse().withStatus(status).withBody("{}")));
    }

    @Test
    void eachRunIsNamedOnce() {
        job("11", "1", HEAD);
        job("12", "1", HEAD);
        job("21", "2", HEAD);
        run("1", "completed");
        run("2", "completed");
        assertEquals(new CheckRerun(RerunState.POSSIBLE, List.of("1", "2")), lander.rerunOf(repo, HEAD,
                List.of(failed("11", "failure"), failed("12", "timed_out"), failed("21", "failure"))));
    }

    @ParameterizedTest
    @CsvSource({"queued,NOT_YET", "in_progress,NOT_YET", "waiting,IMPOSSIBLE", "completed,POSSIBLE"})
    void aRunMustHaveEnded(String status, RerunState expected) {
        job("11", "1", HEAD);
        run("1", status);
        assertEquals(expected, lander.rerunOf(repo, HEAD, List.of(failed("11", "failure"))).state());
    }

    @Test
    void oneCheckThatCannotRunAgainLeavesAllOfThem() {
        job("11", "1", HEAD);
        run("1", "completed");
        FailedCheck good = failed("11", "failure");
        assertEquals(CheckRerun.IMPOSSIBLE, lander.rerunOf(repo, HEAD, List.of(good, failed(null, "error"))), "a commit status");
        assertEquals(CheckRerun.IMPOSSIBLE, lander.rerunOf(repo, HEAD, List.of(good, failed("11", "cancelled"))), "a person may have cancelled it");
        assertEquals(CheckRerun.IMPOSSIBLE, lander.rerunOf(repo, HEAD, List.of(good, failed("99", "failure"))), "not found");
        assertEquals(CheckRerun.IMPOSSIBLE, lander.rerunOf(repo, HEAD, List.of()));
    }

    @Test
    void aJobOfAnotherCommitIsNotStarted() {
        job("11", "1", "c".repeat(40));
        run("1", "completed");
        assertEquals(CheckRerun.IMPOSSIBLE, lander.rerunOf(repo, HEAD, List.of(failed("11", "failure"))));
    }

    @Test
    void aReadThatFailedSaysNothing() {
        api.stubFor(get(urlEqualTo(ACTIONS + "jobs/11")).willReturn(aResponse().withStatus(502)));
        assertThrows(GitHubApiException.class, () -> lander.rerunOf(repo, HEAD, List.of(failed("11", "failure"))));
    }

    @ParameterizedTest
    @CsvSource({"201,STARTED", "403,REFUSED", "404,REFUSED", "502,FAILED"})
    void theAnswerIsKeptApart(int status, RerunAnswer expected) {
        again("1", status);
        assertEquals(expected, lander.rerunFailed(repo, List.of("1")));
        api.verify(1, postRequestedFor(urlEqualTo(ACTIONS + "runs/1/rerun-failed-jobs")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1,2", "2,1"})
    void oneRunThatStartedIsEnough(String order) {
        again("1", 201);
        again("2", 403);
        assertEquals(RerunAnswer.STARTED, lander.rerunFailed(repo, List.of(order.split(","))));
    }

    @Test
    void aLostAnswerIsNoRefusal() {
        api.stubFor(post(urlEqualTo(ACTIONS + "runs/1/rerun-failed-jobs")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertEquals(RerunAnswer.FAILED, lander.rerunFailed(repo, List.of("1")));
    }
}
