package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The CI checks, a job's log tail and the code scanning alerts a review reads (review quality increment 6a). */
class GitHubCiReadsTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String COMMIT = "abc123";
    private static final String CHECKS = "/repos/TEST-owner/TEST-repo/commits/abc123/check-runs?filter=latest&per_page=100&page=";
    private static final String STATUS = "/repos/TEST-owner/TEST-repo/commits/abc123/status?per_page=100";
    private static final String LOG = "/repos/TEST-owner/TEST-repo/actions/jobs/101/logs";
    private static final String ALERTS = "/repos/TEST-owner/TEST-repo/code-scanning/alerts?ref=refs%2Fpull%2F7%2Fmerge"
            + "&state=open&per_page=100";

    private WireMockServer server;
    private GitHubClient client;
    private GitHubDiffSource source;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        client = new GitHubClient(
                new GitHubConfig("http://localhost:" + server.port(), "test-token", "test-secret"), new ObjectMapper());
        source = new GitHubDiffSource(client);
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    /**
     * The log handle is the Actions job id from the job page the check run links to, never the check run's own id:
     * GitHub does not promise the two are equal (review of PR #493). Here they differ.
     */
    @Test
    void checkRunsEachNameOnceWithTheJobIdOfAnActionsJob() {
        stub(CHECKS + 1, 200, """
                {"total_count":5,"check_runs":[
                 {"id":901,"name":"TEST-build","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                  "details_url":"https://github.com/TEST-owner/TEST-repo/actions/runs/7001/job/101"},
                 {"id":902,"name":"TEST-scan","status":"completed","conclusion":"SUCCESS","app":{"slug":"other-app"},
                  "details_url":"https://example.invalid/actions/runs/1/job/2"},
                 {"id":903,"name":"TEST-slow","status":"in_progress","conclusion":null,"app":{"slug":"github-actions"},
                  "details_url":"https://github.com/TEST-owner/TEST-repo/actions/runs/7001/job/103?pr=7"},
                 {"id":904,"name":"TEST-nolink","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                  "details_url":"https://github.com/TEST-owner/TEST-repo/runs/904"},
                 {"id":905,"name":"TEST-build","status":"completed","conclusion":"success","app":{"slug":"github-actions"},
                  "details_url":"https://github.com/TEST-owner/TEST-repo/actions/runs/7002/job/105"}]}""");

        assertEquals(List.of(new CheckRun("TEST-build", "failure", "101"), new CheckRun("TEST-scan", "success", null),
                        new CheckRun("TEST-slow", "in_progress", "103"), new CheckRun("TEST-nolink", "failure", null)),
                source.fetchCheckRuns(REPO, COMMIT));
        server.verify(0, getRequestedFor(urlEqualTo(STATUS)));
    }

    /** The commit statuses are their own read, under their own permission (review of PR #493). */
    @Test
    void statusesEachNameOnceWithNoLog() {
        stub(STATUS, 200, """
                {"state":"failure","statuses":[{"context":"TEST-legacy","state":"ERROR"},
                 {"context":"TEST-legacy","state":"success"},{"context":"TEST-other","state":"pending"}]}""");

        assertEquals(List.of(new CheckRun("TEST-legacy", "error", null), new CheckRun("TEST-other", "pending", null)),
                source.fetchCommitStatuses(REPO, COMMIT));
    }

    @Test
    void completeReadsSelectNewerRunsAndStatusesEvenWhenAnOlderFailureAppearsFirst() {
        stub(CHECKS + 1, 200, """
                {"total_count":3,"check_runs":[
                 {"id":11,"name":"TEST-build","status":"completed","conclusion":"failure"},
                 {"id":13,"name":"TEST-build","status":"in_progress"},
                 {"id":12,"name":"TEST-build","status":"completed","conclusion":"failure"}]}
                """);
        stub(STATUS, 200, """
                {"statuses":[{"id":9,"context":"TEST-status","state":"error"},
                             {"id":10,"context":"TEST-status","state":"success"}]}
                """);
        var strict = source.requiringCompleteChecks();
        assertEquals(List.of(new CheckRun("TEST-build", "in_progress", null)), strict.fetchCheckRuns(REPO, COMMIT));
        assertEquals(List.of(new CheckRun("TEST-status", "success", null)), strict.fetchCommitStatuses(REPO, COMMIT));
    }

    @Test
    void incompleteInventoryCannotBeUsedForARepair() {
        stub(CHECKS + 1, 200, """
                {"total_count":2,"check_runs":[{"name":"TEST-build","status":"completed","conclusion":"failure"}]}
                """);
        stub(STATUS, 200, """
                {"total_count":2,"statuses":[{"context":"TEST-status","state":"error"}]}
                """);
        var strict = source.requiringCompleteChecks();
        assertThrows(IllegalStateException.class, () -> strict.fetchCheckRuns(REPO, COMMIT));
        assertThrows(IllegalStateException.class, () -> strict.fetchCommitStatuses(REPO, COMMIT));
        assertEquals(1, source.fetchCheckRuns(REPO, COMMIT).size());
        assertEquals(1, source.fetchCommitStatuses(REPO, COMMIT).size());
    }

    @Test
    void aFullPageReadsTheNextOne() {
        StringBuilder page = new StringBuilder("{\"check_runs\":[");
        for (int i = 0; i < 100; i++) {
            page.append(i == 0 ? "" : ",").append("{\"id\":").append(i + 1).append(",\"name\":\"TEST-").append(i)
                    .append("\",\"status\":\"completed\",\"conclusion\":\"success\"}");
        }
        stub(CHECKS + 1, 200, page.append("]}").toString());
        stub(CHECKS + 2, 200, "{\"check_runs\":[{\"id\":900,\"name\":\"TEST-last\",\"status\":\"completed\","
                + "\"conclusion\":\"failure\"}]}");

        List<CheckRun> runs = source.fetchCheckRuns(REPO, COMMIT);

        assertEquals(101, runs.size());
        assertEquals("TEST-last", runs.getLast().name());
        server.verify(0, getRequestedFor(urlEqualTo(CHECKS + 3)));
    }

    @Test
    void aRefusedCheckReadThrowsWithItsStatus() {
        stub(CHECKS + 1, 403, "{\"message\":\"Resource not accessible by integration\"}");

        GitHubApiException refused = assertThrows(GitHubApiException.class, () -> source.fetchCheckRuns(REPO, COMMIT));
        assertEquals(403, refused.status());
    }

    @Test
    void aJobLogIsReadByItsIdAndOnlyItsTailKept() {
        stub(LOG, 200, "x".repeat(5_000) + "TEST end of log");

        LogTail tail = source.fetchCheckLogTail(REPO, new CheckRun("TEST-build", "failure", "101"), 100);

        assertEquals("x".repeat(85) + "TEST end of log", tail.text());
        assertTrue(tail.reachedEnd());
    }

    /** The handle is the forge's number; anything else never reaches a URL path. */
    @Test
    void aCheckWithoutANumericLogHandleHasNoLog() {
        assertNull(source.fetchCheckLogTail(REPO, new CheckRun("TEST", "failure", null), 100));
        assertNull(source.fetchCheckLogTail(REPO, new CheckRun("TEST", "failure", "../../secrets"), 100));
        server.verify(0, getRequestedFor(urlPathMatching(".*")));
    }

    @Test
    void anExpiredLogThrowsWithItsStatus() {
        stub(LOG, 410, "{\"message\":\"gone\"}");

        GitHubApiException gone = assertThrows(GitHubApiException.class,
                () -> source.fetchCheckLogTail(REPO, new CheckRun("TEST-build", "failure", "101"), 100));
        assertEquals(410, gone.status());
    }

    /**
     * A host that sends the headers and then stalls must not hold the diff-fetch: the request timeout bounds only the
     * wait for headers, so the body has its own deadline (review of PR #493, code-quality H-1).
     */
    @Test
    void aBodyThatStallsAfterItsHeadersEndsAtTheDeadline() {
        server.stubFor(get(urlEqualTo(LOG)).willReturn(aResponse().withStatus(200).withBody("y".repeat(4_000))
                .withChunkedDribbleDelay(4, 20_000)));

        GitHubApiException late = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(
                GitHubApiException.class, () -> client.getTail(LOG, 100, Duration.ofMillis(500))));
        assertEquals(408, late.status());
    }

    @Test
    void openAlertsOnThePullRequestsMergeRef() {
        stub(ALERTS, 200, """
                [{"number":1,"rule":{"id":"java/sql-injection","severity":"error","security_severity_level":"high",
                  "description":"TEST description"},"tool":{"name":"CodeQL"},
                  "most_recent_instance":{"location":{"path":"src/A.java","start_line":12},
                  "message":{"text":"TEST tainted query"}}},
                 {"number":2,"rule":{"id":"TEST-rule","severity":"warning","description":"TEST fallback"},
                  "tool":{"name":"Semgrep OSS"},"most_recent_instance":{"location":{"path":"src/B.java"}}},
                 {"number":3,"rule":{"id":"TEST-no-path"},"tool":{"name":"CodeQL"},"most_recent_instance":{}}]""");

        assertEquals(List.of(
                        new ScanningAlert("CodeQL", "java/sql-injection", "high", "src/A.java", 12, "TEST tainted query"),
                        new ScanningAlert("Semgrep OSS", "TEST-rule", "warning", "src/B.java", 0, "TEST fallback")),
                source.fetchScanningAlerts(REPO, 7));
    }

    /** No code scanning, or no analysis of this pull request yet: the normal case, not an error. */
    @Test
    void noCodeScanningIsNoAlerts() {
        stub(ALERTS, 404, "{\"message\":\"no analysis found\"}");

        assertEquals(List.of(), source.fetchScanningAlerts(REPO, 7));
    }

    @Test
    void aRefusedAlertReadThrowsWithItsStatus() {
        stub(ALERTS, 403, "{\"message\":\"Resource not accessible by integration\"}");

        GitHubApiException refused = assertThrows(GitHubApiException.class, () -> source.fetchScanningAlerts(REPO, 7));
        assertEquals(403, refused.status());
    }

    @Test
    void aCutCharacterIsDropped() throws Exception {
        byte[] body = ("ab" + "é".repeat(10)).getBytes(StandardCharsets.UTF_8);

        // é is two bytes: a five-byte tail starts inside one, and that half is dropped.
        GitHubClient.Tail tail = GitHubClient.tail(new ByteArrayInputStream(body), 5, Long.MAX_VALUE);
        assertEquals("éé", tail.text());
        assertTrue(tail.reachedEnd());
    }

    /**
     * Past the read cap the tail is of what was read, and it says so: the text after the cap is never in it (review of
     * PR #493, code-quality M-2).
     */
    @Test
    void aBodyPastTheReadCapIsNotItsEnd() throws Exception {
        byte[] body = "0123456789TEST-AFTER-THE-CAP".getBytes(StandardCharsets.UTF_8);

        GitHubClient.Tail tail = GitHubClient.tail(new ByteArrayInputStream(body), 4, 10);

        assertEquals("6789", tail.text());
        assertFalse(tail.reachedEnd());
    }

    @Test
    void aBodyExactlyAtTheReadCapReachedItsEnd() throws Exception {
        GitHubClient.Tail tail = GitHubClient.tail(new ByteArrayInputStream(
                "0123456789".getBytes(StandardCharsets.UTF_8)), 4, 10);

        assertEquals("6789", tail.text());
        assertTrue(tail.reachedEnd());
    }

    private void stub(String url, int status, String body) {
        server.stubFor(get(urlEqualTo(url)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }
}
