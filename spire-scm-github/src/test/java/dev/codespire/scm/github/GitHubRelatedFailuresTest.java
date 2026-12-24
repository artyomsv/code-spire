package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

class GitHubRelatedFailuresTest {
    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String BASE = "/repos/" + REPO.full();
    private static final String CHECK = BASE + "/check-runs/901";
    private static final String JOB = BASE + "/actions/jobs/101";
    private static final String PAGE = BASE + "/actions/runs/7001/jobs?filter=latest&per_page=100&page=";
    private static final String HEAD = "b".repeat(40);
    private static final FailedCheck FAILED = new FailedCheck("summary", "failure", "", "", List.of(), "101", "901");
    private static final String ORIGIN = """
            {"id":901,"head_sha":"%s","app":{"slug":"github-actions"},"status":"completed","conclusion":"failure"}
            """.formatted(HEAD);

    private final WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private GitHubDiffSource source;

    @BeforeEach void start() {
        server.start();
        source = new GitHubDiffSource(new GitHubClient(
                new GitHubConfig(server.baseUrl(), "test-token", "test-secret"), new ObjectMapper()));
        stub(CHECK, ORIGIN);
        stub(JOB, job(101));
    }

    @AfterEach void stop() {
        server.stop();
    }

    @Test void distinctHandlesAndUntrustedNamesWithoutDependencyClaimsOrDiagnosticRequests() {
        stub(PAGE + 1, page(6, job(101), job(102), job(103), job(104).replace("failure", "success"),
                job(105).replace("completed", "in_progress"), job(106).replace("\"run_attempt\":2", "\"run_attempt\":1")));
        assertEquals(new RelatedFailures(List.of(
                new RelatedJob("TEST-same", "102", "902", false),
                new RelatedJob("TEST-same", "103", "903", false)), true), read());
        trace(CHECK, JOB, PAGE + 1);
    }

    @Test void foreignRowsCannotSupplyHandlesEvenWithTheSameNameOrWorkflow() {
        stub(PAGE + 1, page(8, job(101), job(102),
                job(103).replace("TEST-owner", "other"),
                job(104).replace("7001", "7002"),
                job(105).replace("7001", "7003").replace("TEST-workflow", "other"),
                job(106).replace(HEAD, "a".repeat(40)),
                job(107).replace(server.baseUrl(), "https://foreign.invalid"),
                job(108).replace("/check-runs/908", "/check-runs/908?redirect=1")));
        assertEquals(new RelatedFailures(List.of(new RelatedJob("TEST-same", "102", "902", false)), false), read());
        trace(CHECK, JOB, PAGE + 1);
    }

    @Test void otherAppCannotClaimAnActionsJob() {
        stub(CHECK, ORIGIN.replace("github-actions", "other"));
        assertEquals(RelatedFailures.NONE, read());
        trace(CHECK);
    }

    @Test void mismatchedCheckOrHeadStopsBeforeJobLookup() {
        for (String invalid : List.of(ORIGIN.replace("901", "902"), ORIGIN.replace(HEAD, "wrong"),
                ORIGIN.replace("slug", "missing"), ORIGIN.replace("failure", "success"))) {
            stub(CHECK, invalid);
            assertEquals(RelatedFailures.INCOMPLETE, read());
            trace(CHECK);
            server.resetRequests();
        }
    }

    @Test void missingOrMalformedBindingStopsBeforeListing() {
        String job = job(101);
        for (String invalid : List.of(job.replace("901", "902"), job.replace("101", "102"),
                job.replace(HEAD, "wrong"), job.replace("run_id", "missing"), job.replace("check_run_url", "missing"),
                job.replace("TEST-repo", "other"), job.replace("7001", "0"), job.replace("run_attempt", "missing"))) {
            stub(JOB, invalid);
            assertEquals(RelatedFailures.INCOMPLETE, read());
            trace(CHECK, JOB);
            server.resetRequests();
        }
    }

    @Test void completeEmptyDiffersFromSupersededAmbiguousOrShortListings() {
        stub(PAGE + 1, page(1, job(101)));
        assertEquals(RelatedFailures.NONE, read());
        for (String invalid : List.of(page(1, job(102)), page(2, job(101), job(102).replace("902", "901")),
                page(2, job(101), job(101)), page(2, job(101), job(102).replace("\"run_attempt\":2", "\"run_attempt\":3")),
                page(2, job(101).replace("901", "909"), job(102)), page(3, job(101), job(102)),
                page(301, job(101)), "{}")) {
            stub(PAGE + 1, invalid);
            assertEquals(RelatedFailures.INCOMPLETE, read());
        }
    }

    @Test void originalCanAppearOnLastPageButMissingOrChangingPagesCannotAuthorizeExpansion() {
        String[] rows = IntStream.range(102, 202).mapToObj(i -> i == 102 ? job(i) : job(i).replace("failure", "success"))
                .toArray(String[]::new);
        stub(PAGE + 1, page(101, rows));
        server.stubFor(get(urlEqualTo(PAGE + 2)).willReturn(aResponse().withStatus(408).withBody("TEST-private")));
        assertEquals(RelatedFailures.INCOMPLETE, read());
        trace(CHECK, JOB, PAGE + 1, PAGE + 2);
        stub(PAGE + 2, page(102, job(101), job(202)));
        assertEquals(RelatedFailures.INCOMPLETE, read());
        stub(PAGE + 2, page(101, job(101)));
        assertEquals(new RelatedFailures(List.of(new RelatedJob("TEST-same", "102", "902", false)), true), read());
    }

    private RelatedFailures read() {
        return source.fetchRelatedFailures(REPO, HEAD, FAILED);
    }

    private String job(int id) {
        return """
                {"id":%d,"run_id":7001,"run_attempt":2,"head_sha":"%s","name":"TEST-same","workflow_name":"TEST-workflow",
                 "status":"completed","conclusion":"failure","check_run_url":"%s/check-runs/%d"}
                """.formatted(id, HEAD, server.baseUrl() + BASE, id + 800);
    }

    private static String page(int total, String... jobs) {
        return "{\"total_count\":" + total + ",\"jobs\":[" + String.join(",", jobs) + "]}";
    }

    private void stub(String path, String json) {
        server.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(200).withBody(json)));
    }

    private void trace(String... paths) {
        assertEquals(List.of(paths).stream().sorted().toList(),
                server.getAllServeEvents().stream().map(event -> event.getRequest().getUrl()).sorted().toList());
    }
}
