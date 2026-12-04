package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The CI checks, a job's log tail and the code scanning alerts a review reads (review quality increment 6a). */
class GitHubCiReadsTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String COMMIT = "abc123";
    private static final String CHECKS = "/repos/TEST-owner/TEST-repo/commits/abc123/check-runs?filter=latest&per_page=100&page=";
    private static final String STATUS = "/repos/TEST-owner/TEST-repo/commits/abc123/status?per_page=100";
    private static final String ALERTS = "/repos/TEST-owner/TEST-repo/code-scanning/alerts?ref=refs%2Fpull%2F7%2Fmerge"
            + "&state=open&per_page=100";

    private WireMockServer server;
    private GitHubDiffSource source;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        source = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig("http://localhost:" + server.port(), "test-token", "test-secret"), new ObjectMapper()));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void checkRunsThenStatusesEachNameOnce() {
        stub(CHECKS + 1, 200, """
                {"total_count":3,"check_runs":[
                 {"id":101,"name":"TEST-build","status":"completed","conclusion":"failure","app":{"slug":"github-actions"}},
                 {"id":102,"name":"TEST-scan","status":"completed","conclusion":"SUCCESS","app":{"slug":"other-app"}},
                 {"id":103,"name":"TEST-slow","status":"in_progress","conclusion":null,"app":{"slug":"github-actions"}}]}""");
        stub(STATUS, 200, """
                {"state":"failure","statuses":[{"context":"TEST-build","state":"success"},
                 {"context":"TEST-legacy","state":"error"}]}""");

        assertEquals(List.of(new CheckRun("TEST-build", "failure", "101"), new CheckRun("TEST-scan", "success", null),
                        new CheckRun("TEST-slow", "in_progress", "103"), new CheckRun("TEST-legacy", "error", null)),
                source.fetchCheckRuns(REPO, COMMIT));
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
        stub(STATUS, 200, "{\"statuses\":[]}");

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
        stub("/repos/TEST-owner/TEST-repo/actions/jobs/101/logs", 200, "x".repeat(5_000) + "TEST end of log");

        assertEquals("x".repeat(85) + "TEST end of log",
                source.fetchCheckLogTail(REPO, new CheckRun("TEST-build", "failure", "101"), 100));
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
        stub("/repos/TEST-owner/TEST-repo/actions/jobs/101/logs", 410, "{\"message\":\"gone\"}");

        GitHubApiException gone = assertThrows(GitHubApiException.class,
                () -> source.fetchCheckLogTail(REPO, new CheckRun("TEST-build", "failure", "101"), 100));
        assertEquals(410, gone.status());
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
    void theTailStopsAtTheReadCapAndDropsACutCharacter() throws Exception {
        byte[] body = ("ab" + "é".repeat(10)).getBytes(StandardCharsets.UTF_8);

        // é is two bytes: a five-byte tail starts inside one, and that half is dropped.
        assertEquals("éé", GitHubClient.tail(new ByteArrayInputStream(body), 5, Long.MAX_VALUE));
        // Only the first eight bytes are read: "ab" and three é.
        assertEquals("éé", GitHubClient.tail(new ByteArrayInputStream(body), 4, 8));
        assertEquals("ab", GitHubClient.tail(new ByteArrayInputStream("ab".getBytes(StandardCharsets.UTF_8)), 100, 100));
    }

    private void stub(String url, int status, String body) {
        server.stubFor(get(urlEqualTo(url)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }
}
