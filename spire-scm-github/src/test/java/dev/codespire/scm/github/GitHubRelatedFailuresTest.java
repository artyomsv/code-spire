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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.stream.IntStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    private static final String RUN = BASE + "/actions/runs/7001";
    private static final String PATH = ".github/workflows/build.yml";
    private static final String PARENT = "a".repeat(40);
    private static final String META = """
            {"id":7001,"run_attempt":2,"path":"%s","head_sha":"%s","repository":{"full_name":"%s"},
            "event":"pull_request","pull_requests":[{"head":{"sha":"%s"},"base":{"sha":"%s"}}]}
            """.formatted(PATH, HEAD, REPO.full(), HEAD, PARENT);
    private static final String WORKFLOW = """
            on: pull_request
            jobs:
              tier:
                name: suite (part ${{ matrix.shard }}/3)
                runs-on: ubuntu-latest
                strategy:
                  fail-fast: false
                  matrix:
                    shard: [1, 2, 3]
                steps:
                  - run: test
              other:
                runs-on: ubuntu-latest
                steps:
                  - run: lint
              summary:
                needs: [tier]
                if: always()
                runs-on: ubuntu-latest
                timeout-minutes: 5
                steps:
                  - name: Check results
                    env:
                      RESULTS: ${{ join(needs.*.result, ' ') }}
                    run: |
                      echo "results: $RESULTS"
                      for result in $RESULTS; do
                        [ "$result" = success ] || exit 1
                      done
            """;

    private void workflow(String ref, String yaml) {
        byte[] bytes = yaml.getBytes(StandardCharsets.UTF_8);
        stub(BASE + "/contents/" + PATH + "?ref=" + ref, """
                {"path":"%s","type":"file","size":%d,"encoding":"base64","content":"%s"}
                """.formatted(PATH, bytes.length, Base64.getEncoder().encodeToString(bytes)));
    }

    private String listing() {
        String summary = job(101).replace("TEST-same", "summary").replaceFirst("\\{", """
                {"steps":[{"name":"Check results","status":"completed","conclusion":"failure"}],
                """);
        return page(5, summary, job(102).replace("TEST-same", "suite (part 1/3)"),
                job(103).replace("TEST-same", "suite (part 2/3)"),
                job(104).replace("TEST-same", "suite (part 3/3)").replace("failure", "success"),
                job(105).replace("TEST-same", "other"));
    }

    private String withSuccess(String name) {
        return listing().replace("\"steps\":[", """
                "steps":[{"name":"%s","status":"completed","conclusion":"success"},
                """.formatted(name));
    }

    private List<String> aggregated() {
        return read().jobs().stream().filter(RelatedJob::aggregated).map(RelatedJob::logRef).toList();
    }

    @Test void onlyFailedShardsOfTheExecutedDefinitionAreCauses() {
        stub(PAGE + 1, listing());
        stub(RUN, META);
        workflow(HEAD, WORKFLOW);
        assertEquals(List.of(), aggregated());
        workflow(PARENT, WORKFLOW + "# changed");
        assertEquals(List.of(), aggregated());
        workflow(PARENT, WORKFLOW);
        assertEquals(List.of("102", "103"), aggregated());
        stub(PAGE + 1, withSuccess("Set up job"));
        assertEquals(List.of("102", "103"), aggregated());
        stub(PAGE + 1, withSuccess("Build"));
        assertEquals(List.of(), aggregated());
        stub(PAGE + 1, listing());
        for (String invalid : List.of(META.replace("7001", "7002"), META.replace("7001", "\"7001\""), META.replace(HEAD, PARENT),
                META.replace("TEST-owner", "other"), META.replace("attempt\":2", "attempt\":1"),
                META.replace(PATH, "../build.yml"), META.replace("pull_request", "pull_request_target"))) {
            stub(RUN, invalid);
            assertEquals(List.of(), aggregated());
        }
    }

    @Test void aRunnerPhaseCannotProveTheResultScriptFailed() {
        stub(RUN, META.replace("\"pull_request\"", "\"push\""));
        for (String phase : List.of("Set up job", "Complete job")) {
            workflow(HEAD, WORKFLOW.replace("Check results", phase));
            stub(PAGE + 1, listing().replace("Check results", phase));
            assertEquals(List.of(), aggregated());
        }
    }

    @Test void independentWorkAmbiguityAndUnexplainedResultsPreventGrouping() {
        stub(PAGE + 1, listing());
        stub(RUN, META.replace("\"pull_request\"", "\"push\""));
        for (String invalid : List.of(WORKFLOW + "        run: test\n", WORKFLOW + "      - run: test\n",
                WORKFLOW + "          test\n", WORKFLOW.replace("always()", "failure()"),
                WORKFLOW.replace("shard: [1, 2, 3]", "shard: [1, 2, 2]"),
                WORKFLOW.replace("  other:", "  other:\n    name: summary"),
                WORKFLOW.replace("needs: [tier]", "needs: [tier, missing]"),
                WORKFLOW.replace("jobs:", "jobs: &alias"), WORKFLOW + "---\njobs: {}",
                WORKFLOW + "#".repeat(GitHubWorkflowSummary.LIMIT))) {
            workflow(HEAD, invalid);
            assertEquals(List.of(), aggregated());
        }
        workflow(HEAD, WORKFLOW);
        for (String invalid : List.of(listing().replace("success", "skipped"), listing().replace("success", "cancelled"),
                listing().replace("Check results", "Set up job"), listing().replace("part 3", "part 1"))) {
            stub(PAGE + 1, invalid);
            assertEquals(List.of(), aggregated());
        }
    }

    @Test void onlyCompleteReviewedTreesCanVerifyDiagnosticPaths() {
        String path = BASE + "/git/trees/" + HEAD + "?recursive=1";
        String body = """
                {"truncated":false,"tree":[{"type":"blob","path":"src/Test.java"},{"type":"tree","path":"src"}]}
                """;
        stub(path, body);
        assertEquals(List.of("src/Test.java"), source.fetchDiagnosticPaths(REPO, HEAD));
        stub(path, body.replace("false", "true"));
        assertNull(source.fetchDiagnosticPaths(REPO, HEAD));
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
