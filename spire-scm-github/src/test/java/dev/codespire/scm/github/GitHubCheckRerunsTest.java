package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import dev.codespire.contract.port.CheckReruns;
import dev.codespire.contract.port.CheckReruns.Answer;
import dev.codespire.contract.port.CheckReruns.Possible;
import dev.codespire.contract.port.CheckReruns.Run;
import dev.codespire.contract.port.CheckReruns.State;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GitHubCheckRerunsTest {
    private static final String ACTIONS = "/repos/TEST-owner/TEST-repo/actions/";
    private static final String HEAD = "b".repeat(40);
    private static final Possible NOT_POSSIBLE = Possible.not(State.IMPOSSIBLE);
    private final RepoRef repo = new RepoRef("TEST-owner", "TEST-repo");
    private WireMockServer api;
    private CheckReruns reruns;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        reruns = new GitHubPullRequestLander(new GitHubClient(
                new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper())).checkReruns();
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
                "{\"id\":" + id + ",\"run_attempt\":2,\"run_id\":" + run + ",\"head_sha\":\"" + head + "\"}")));
    }

    private void run(String id, String status) {
        run(id, status, "failure", 2);
    }

    private void run(String id, String status, String conclusion, int attempt) {
        api.stubFor(get(urlEqualTo(ACTIONS + "runs/" + id)).willReturn(okJson("{\"id\":" + id + ",\"status\":\"" + status
                + "\",\"conclusion\":\"" + conclusion + "\",\"run_attempt\":" + attempt + "}")));
        jobs(id, 2, "failure", "success");
    }

    private void jobs(String run, int total, String... conclusions) {
        String jobs = Stream.of(conclusions).map(end -> "{\"conclusion\":\"" + end + "\"}").collect(Collectors.joining(","));
        api.stubFor(get(urlEqualTo(ACTIONS + "runs/" + run + "/jobs?filter=latest&per_page=100"))
                .willReturn(okJson("{\"total_count\":" + total + ",\"jobs\":[" + jobs + "]}")));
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
        assertEquals(new Possible(State.POSSIBLE, List.of(new Run("1", 2), new Run("2", 2))), reruns.possible(repo, HEAD,
                List.of(failed("11", "failure"), failed("12", "timed_out"), failed("21", "failure"))));
    }

    @ParameterizedTest
    @CsvSource({"queued,NOT_YET", "in_progress,NOT_YET", "waiting,IMPOSSIBLE", "completed,POSSIBLE"})
    void aRunMustHaveEnded(String status, State expected) {
        job("11", "1", HEAD);
        run("1", status);
        assertEquals(expected, reruns.possible(repo, HEAD, List.of(failed("11", "failure"))).state());
    }

    @Test
    void oneCheckThatCannotRunAgainLeavesAllOfThem() {
        job("11", "1", HEAD);
        run("1", "completed");
        FailedCheck good = failed("11", "failure");
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(good, failed(null, "error"))), "a commit status");
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(good, failed("11", "cancelled"))), "a person may have cancelled it");
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(good, failed("99", "failure"))), "not found");
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of()));
    }

    @Test
    void aRunThatAPersonCancelledStaysCancelled() {
        job("11", "1", HEAD);
        run("1", "completed", "cancelled", 2);
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(failed("11", "failure"))));
    }

    /** GitHub starts what depends on a failed job too, so a cancelled job outside the review gate counts. */
    @Test
    void aRunWithACancelledJobIsLeftAlone() {
        job("11", "1", HEAD);
        run("1", "completed");
        jobs("1", 2, "failure", "cancelled");
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(failed("11", "failure"))));
        jobs("1", 101, "failure", "success");
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(failed("11", "failure"))), "a list that is not complete");
    }

    @Test
    void aJobOfAnOlderAttemptSaysNothingAboutTheRunNow() {
        job("11", "1", HEAD);
        run("1", "completed", "failure", 3);
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(failed("11", "failure"))));
    }

    @Test
    void aListThatMayBeCutStartsNothing() {
        job("11", "1", HEAD);
        run("1", "completed");
        List<FailedCheck> whole = Collections.nCopies(PullRequestLander.MAX_FAILED_CHECKS - 1, failed("11", "failure"));
        assertEquals(State.POSSIBLE, reruns.possible(repo, HEAD, whole).state());
        List<FailedCheck> full = Collections.nCopies(PullRequestLander.MAX_FAILED_CHECKS, failed("11", "failure"));
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, full));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void anAccountThatMayNotReadTheJobIsRefused(int status) {
        api.stubFor(get(urlEqualTo(ACTIONS + "jobs/11")).willReturn(aResponse().withStatus(status)));
        assertEquals(State.REFUSED, reruns.possible(repo, HEAD, List.of(failed("11", "failure"))).state());
    }

    @Test
    void aRunIdThatIsNoNumberIsNeverSent() {
        assertEquals(Answer.REFUSED, reruns.start(repo, List.of(new Run("1/2", 2))));
        api.verify(0, postRequestedFor(anyUrl()));
    }

    @Test
    void aJobOfAnotherCommitIsNotStarted() {
        job("11", "1", "c".repeat(40));
        run("1", "completed");
        assertEquals(NOT_POSSIBLE, reruns.possible(repo, HEAD, List.of(failed("11", "failure"))));
    }

    @Test
    void aReadThatFailedSaysNothing() {
        api.stubFor(get(urlEqualTo(ACTIONS + "jobs/11")).willReturn(aResponse().withStatus(502)));
        assertThrows(GitHubApiException.class, () -> reruns.possible(repo, HEAD, List.of(failed("11", "failure"))));
    }

    @ParameterizedTest
    @CsvSource({"201,STARTED", "401,REFUSED", "403,REFUSED", "404,REFUSED", "502,FAILED"})
    void theAnswerIsKeptApart(int status, Answer expected) {
        run("1", "completed");
        again("1", status);
        assertEquals(expected, reruns.start(repo, List.of(new Run("1", 2))));
        api.verify(1, postRequestedFor(urlEqualTo(ACTIONS + "runs/1/rerun-failed-jobs")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1,2", "2,1"})
    void aRefusalBesideAStartIsKept(String order) {
        run("1", "completed");
        run("2", "completed");
        again("1", 201);
        again("2", 403);
        assertEquals(Answer.PARTLY_REFUSED, reruns.start(repo, Stream.of(order.split(",")).map(id -> new Run(id, 2)).toList()));
    }

    /** A person ran it again, and cancelled that, after it was looked at. */
    @ParameterizedTest
    @CsvSource({"completed,cancelled,2", "completed,failure,3", "in_progress,,2"})
    void aRunThatChangedSinceIsLeftAlone(String status, String conclusion, int attempt) {
        run("1", status, conclusion, attempt);
        run("2", "completed");
        again("1", 201);
        again("2", 201);
        assertEquals(Answer.STARTED, reruns.start(repo, List.of(new Run("1", 2), new Run("2", 2))));
        api.verify(0, postRequestedFor(urlEqualTo(ACTIONS + "runs/1/rerun-failed-jobs")));
        assertEquals(Answer.FAILED, reruns.start(repo, List.of(new Run("1", 2))));
    }

    @Test
    void aLostAnswerIsNoRefusal() {
        run("1", "completed");
        api.stubFor(post(urlEqualTo(ACTIONS + "runs/1/rerun-failed-jobs")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertEquals(Answer.FAILED, reruns.start(repo, List.of(new Run("1", 2))));
    }
}
