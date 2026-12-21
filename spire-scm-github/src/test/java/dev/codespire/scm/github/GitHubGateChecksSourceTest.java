package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The check reads a repair rests on: every result the review gate counts, or no answer at all. */
class GitHubGateChecksSourceTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String HEAD = "a".repeat(40);
    private static final String BASE = "/repos/TEST-owner/TEST-repo";

    private WireMockServer server;
    private DiffSource context;
    private DiffSource strict;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        context = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig("http://localhost:" + server.port(), "test-token", "test-secret"), new ObjectMapper()));
        strict = context.requiringCompleteChecks();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void twoWorkflowsWithTheSameJobNameAreTwoChecks() {
        runs(2, """
                {"id":11,"name":"test","status":"completed","conclusion":"failure","check_suite":{"id":1},
                 "app":{"id":15368,"slug":"github-actions"}},
                {"id":12,"name":"test","status":"completed","conclusion":"success","check_suite":{"id":2},
                 "app":{"id":15368,"slug":"github-actions"}}""");

        assertEquals(List.of("failure", "success"), strict.fetchCheckRuns(REPO, HEAD).stream().map(CheckRun::conclusion).toList());
        assertEquals(1, context.fetchCheckRuns(REPO, HEAD).size(), "the context read still names each job once");
        assertSame(strict, strict.requiringCompleteChecks());
    }

    @Test
    void aCancelledRunANewerRunOfItsWorkflowReplacedIsNotACheck() {
        runs(2, """
                {"id":11,"name":"test","status":"completed","conclusion":"cancelled","check_suite":{"id":1},
                 "app":{"id":15368,"slug":"github-actions"}},
                {"id":12,"name":"test","status":"in_progress","conclusion":null,"check_suite":{"id":2},
                 "app":{"id":15368,"slug":"github-actions"}}""");
        stub("/actions/runs", """
                {"workflow_runs":[{"id":101,"check_suite_id":1,"workflow_id":7,"status":"completed","conclusion":"cancelled"},
                                  {"id":102,"check_suite_id":2,"workflow_id":7,"status":"in_progress","conclusion":null}]}""");

        assertEquals(List.of(new CheckRun("test", "in_progress", null)), strict.fetchCheckRuns(REPO, HEAD));
    }

    @Test
    void aRunWithoutAUsableStateFailsTheRead() {
        for (String run : List.of("""
                {"id":11,"name":"test","status":"completed","conclusion":null}""", """
                {"id":11,"name":"test","status":"completed"}""", """
                {"id":11,"name":"test","status":"completed","conclusion":7}""", """
                {"id":11,"name":"test","conclusion":"failure"}""", """
                {"id":11,"status":"completed","conclusion":"failure"}""")) {
            runs(1, run);
            assertThrows(IllegalStateException.class, () -> strict.fetchCheckRuns(REPO, HEAD), run);
        }
    }

    @Test
    void aStatusWithoutAKnownStateFailsTheRead() {
        for (String status : List.of("""
                {"context":"TEST-status"}""", """
                {"context":"TEST-status","state":null}""", """
                {"context":"TEST-status","state":"TEST-unknown"}""", """
                {"state":"error"}""")) {
            statuses(1, status);
            assertThrows(IllegalStateException.class, () -> strict.fetchCommitStatuses(REPO, HEAD), status);
        }
        for (String state : List.of("success", "failure", "error", "pending")) {
            statuses(1, "{\"context\":\"TEST-status\",\"state\":\"" + state + "\"}");
            assertEquals(List.of(new CheckRun("TEST-status", state, null)), strict.fetchCommitStatuses(REPO, HEAD));
        }
    }

    @Test
    void anIncompleteListFailsTheRead() {
        runs(2, """
                {"id":11,"name":"test","status":"completed","conclusion":"failure"}""");
        statuses(2, """
                {"context":"TEST-status","state":"error"}""");

        assertThrows(IllegalStateException.class, () -> strict.fetchCheckRuns(REPO, HEAD));
        assertThrows(IllegalStateException.class, () -> strict.fetchCommitStatuses(REPO, HEAD));
        assertEquals(1, context.fetchCheckRuns(REPO, HEAD).size());
        assertEquals(1, context.fetchCommitStatuses(REPO, HEAD).size());
    }

    private void runs(int total, String rows) {
        stub("/commits/" + HEAD + "/check-runs", "{\"total_count\":" + total + ",\"check_runs\":[" + rows + "]}");
    }

    private void statuses(int total, String rows) {
        stub("/commits/" + HEAD + "/status", "{\"total_count\":" + total + ",\"statuses\":[" + rows + "]}");
    }

    private void stub(String path, String body) {
        server.stubFor(get(urlPathEqualTo(BASE + path)).willReturn(okJson(body)));
    }
}
