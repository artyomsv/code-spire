package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.EventStore;
import dev.codespire.contract.review.Finding;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.arc.ClientProxy;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import static com.github.tomakehurst.wiremock.client.WireMock.*;

abstract class WorkReviewChecksFixture extends WorkReviewFixFixture {
    private int round;
    @Inject EventStore events;
    @Inject WorkReviewCheckRepairs checkRepairs;

    @AfterEach void removeReviewStream() throws Exception {
        if (review != null) execute("DELETE FROM event_log WHERE stream_id=?", review);
    }

    private void header(String id) {
        var execution = store.load(id).progress().execution();
        var repo = sources.get(source).orElseThrow().repository();
        var run = runs.find(execution.runId()).orElseThrow();
        review = ReviewIds.reviewId(repo, execution.pullRequest().number());
        reviews.claimRepository(review, repository, repo, 901);
        reviews.registerRunHeader(new ReviewProjection.RunHeader(review, ++round, repo, 901, "TEST work", "TEST author",
                "900123", run.branch(), run.baseBranch(), execution.head(), execution.pullRequest().url(), "github"));
        reviews.setPrState(review, "OPEN");
    }

    private EventEnvelope recordRound(String head, DomainEvent outcome) {
        int next = events.load(review).size();
        var terminal = EventEnvelope.domain(review, next + 1, review, null, outcome);
        events.append(review, next, List.of(
                EventEnvelope.domain(review, next, review, null, new DomainEvent.ReviewRequested(head, "TEST")),
                terminal));
        return terminal;
    }

    @Override void reviewedAt(String id, String head, Finding... findings) {
        header(id);
        projectPosted(head, recordRound(head, new DomainEvent.ReviewCompleted(head, "TEST-summary")), findings);
    }

    // No verdict, label, or findings are posted. Retain any previous findings on the projection.
    void skipped(String id, String reason) throws Exception {
        header(id);
        String head = store.load(id).progress().execution().head();
        domain.on(recordRound(head, new DomainEvent.ReviewCancelled(reason)));
        if (!ChecksWaitStatus.CHECKS_FAILED.equals(reason))
            reviews.updateStatus(review, ChecksWaitStatus.SKIPPED); // Simulate a stale projection.
        execute("""
                INSERT INTO review_checks_wait(review_id,repository_id,head_commit,round,untrusted,state,waiting_since,next_read_at)
                SELECT review_id,repository_id,commit_sha,run_round,false,'skipped',now(),now()+interval '1 hour'
                FROM review_status WHERE review_id=?
                ON CONFLICT (review_id) DO UPDATE SET head_commit=excluded.head_commit, round=excluded.round,
                    state='skipped', next_read_at=excluded.next_read_at
                """, review);
    }

    /** The base branch's commit when a conflict is read; the pull request itself still names {@code BASE}. */
    static final String TIP = "7".repeat(40);

    /** A review of the item's head that waits for checks, whose own read found a conflict. */
    void waitingOnConflict(String id) throws Exception {
        waitingForChecks(id);
        execute("UPDATE review_checks_wait SET conflicting=true WHERE review_id=?", review);
    }

    /** A review of the item's head that waits for checks; no read has said anything of a conflict. */
    void waitingForChecks(String id) throws Exception {
        header(id);
        String head = store.load(id).progress().execution().head();
        int next = events.load(review).size();
        events.append(review, next, List.of(EventEnvelope.domain(review, next, review, null,
                new DomainEvent.ReviewRequested(head, "TEST"))));
        reviews.updateStatus(review, ChecksWaitStatus.WAITING);
        execute("""
                INSERT INTO review_checks_wait(review_id,repository_id,head_commit,round,untrusted,state,waiting_since,next_read_at)
                SELECT review_id,repository_id,commit_sha,run_round,false,'waiting',now(),now()+interval '1 hour'
                FROM review_status WHERE review_id=?
                ON CONFLICT (review_id) DO UPDATE SET head_commit=excluded.head_commit, round=excluded.round,
                    state='waiting', next_read_at=excluded.next_read_at, conflicting=NULL
                """, review);
    }

    /** GitHub says the pull request conflicts, and a required check has never reported. */
    void conflicts(String head) {
        checks(head, null);
        gateReads(head);
        requires("TEST-ci");
        dirty(head);
    }

    void dirty(String head) {
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson("open", false, head, "dirty", null))));
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + TIP + "\"}}")));
    }

    private static final String UNIT_LOG = "PriceTest > roundsUp FAILED";

    void red(String head) {
        red(head, UNIT_LOG);
    }

    private void red(String head, String unitLog) {
        String commit = "/repos/" + scope + "/commits/" + head;
        forge.stubFor(get(urlPathEqualTo(commit + "/check-runs"))
                .withHeader("Authorization", equalTo("Bearer TEST-reviewer-secret")).willReturn(okJson("""
                {"check_runs":[
                  {"id":11,"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                   "details_url":"https://example.invalid/actions/runs/1/job/11"},
                  {"id":12,"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                   "details_url":"https://example.invalid/actions/runs/1/job/12"},
                  {"id":13,"name":"TEST-passing","status":"completed","conclusion":"success"},
                  {"id":15,"name":"TEST-retried","status":"completed","conclusion":"success","app":{"id":7,"slug":"TEST-ci"}},
                  {"id":14,"name":"TEST-retried","status":"completed","conclusion":"cancelled","app":{"id":7,"slug":"TEST-ci"}}]}
                """)));
        forge.stubFor(get(urlPathEqualTo(commit + "/status")).willReturn(okJson("""
                {"statuses":[{"context":"TEST-legacy","state":"error"}]}
                """)));
        gateReads(head);
        String jobs = "/repos/" + scope + "/actions/jobs/";
        forge.stubFor(get(urlEqualTo(jobs + "11/logs")).willReturn(ok("src/Main.ts:7 error TS9999: wrong type TEST-private-value TEST-reviewer-secret")));
        forge.stubFor(get(urlEqualTo(jobs + "12/logs")).willReturn(ok(unitLog)));
    }

    /** What the review gate reads beside the checks: the live pull request, its branch's rules and no annotations. */
    void gateReads(String head) {
        String repo = "/repos/" + scope;
        // The rollup query stays unanswered, so the gate reads by REST; only the workflow files come from GraphQL.
        forge.stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing(head + ":.github/workflows")).willReturn(okJson("""
                {"data":{"repository":{"object":{"entries":[{"object":{"text":"jobs:\\n  TEST-types:\\n  TEST-unit:\\n"}}]}}}}
                """)));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson("open", false, head, "blocked", null))));
        forge.stubFor(get(urlPathMatching(repo + "/check-runs/\\d+/annotations")).willReturn(okJson("[]")));
        forge.stubFor(get(urlPathEqualTo(repo + "/branches/main")).willReturn(okJson("{\"protected\":false}")));
        forge.stubFor(get(urlPathEqualTo(repo + "/rules/branches/main")).willReturn(okJson("[]")));
    }

    /** The target branch requires these checks, and the repository waits for the required ones (the default). */
    void requires(String... checks) {
        String contexts = String.join(",", List.of(checks).stream().map("{\"context\":\"%s\"}"::formatted).toList());
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/rules/branches/main")).willReturn(okJson("""
                [{"type":"required_status_checks","parameters":{"required_status_checks":[%s]}}]
                """.formatted(contexts))));
    }

    /** As {@link #requires(String...)} for one check, pinned to one app. */
    void requires(String check, long app) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/rules/branches/main")).willReturn(okJson("""
                [{"type":"required_status_checks","parameters":{"required_status_checks":[{"context":"%s","integration_id":%d}]}}]
                """.formatted(check, app))));
    }

    /** Replaces the head's check runs. */
    void checkRuns(String head, String rows) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/commits/" + head + "/check-runs"))
                .willReturn(okJson("{\"check_runs\":[" + rows + "]}")));
    }

    /** More statuses than the one page the REST read asks for. */
    void moreStatusesThanOnePage(String head) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/commits/" + head + "/status")).willReturn(okJson("""
                {"total_count":101,"statuses":[{"context":"TEST-legacy","state":"error"}]}
                """)));
    }

    void checkRunsAnswer(String head, int status) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/commits/" + head + "/check-runs"))
                .willReturn(aResponse().withStatus(status)));
    }

    void failedChecks(String id) throws Exception {
        failedChecks(id, UNIT_LOG);
    }

    void failedChecks(String id, String unitLog) throws Exception {
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(store.load(id).progress().execution().head(), unitLog);
    }

    private static final String DEFINITION = """
            on: push
            jobs:
              unit:
                name: TEST-unit (part ${{ matrix.shard }}/2)
                runs-on: ubuntu-latest
                strategy:
                  matrix:
                    shard: [1, 2]
                steps:
                  - run: test
              TEST-types:
                needs: [unit]
                if: always()
                runs-on: ubuntu-latest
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

    void failedShards(String id) throws Exception {
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        gateReads(HEAD);
        String repo = "/repos/" + scope;
        forge.stubFor(get(urlPathEqualTo(repo + "/commits/" + HEAD + "/status")).willReturn(okJson("{\"statuses\":[]}")));
        List<String> checks = new java.util.ArrayList<>();
        List<String> jobs = new java.util.ArrayList<>();
        for (int job = 11; job <= 13; job++) {
            String name = job == 11 ? "TEST-types" : "TEST-unit (part " + (job - 11) + "/2)";
            checks.add("""
                    {"id":%d,"name":"%s","head_sha":"%s","status":"completed","conclusion":"failure",
                     "app":{"slug":"github-actions"},"details_url":"https://example.invalid/actions/runs/1/job/%d"}
                    """.formatted(job + 100, name, HEAD, job));
            jobs.add("""
                    {"id":%d,"name":"%s","run_id":1,"run_attempt":1,"head_sha":"%s","status":"completed",
                     "conclusion":"failure","check_run_url":"%s%s/check-runs/%d",
                     "steps":[{"name":"Check results","status":"completed","conclusion":"failure"}]}
                    """.formatted(job, name, HEAD, forge.baseUrl(), repo, job + 100));
            String log = job == 11 ? "exit code 1" : job == 12 ? "PriceTest > roundsUp FAILED" : "OrderTest > build FAILED";
            forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/" + job + "/logs")).willReturn(ok(log)));
        }
        checkRuns(HEAD, String.join(",", checks));
        forge.stubFor(get(urlEqualTo(repo + "/check-runs/111")).willReturn(okJson(checks.getFirst())));
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/11")).willReturn(okJson(jobs.getFirst())));
        forge.stubFor(get(urlPathEqualTo(repo + "/actions/runs/1/jobs")).willReturn(okJson(
                "{\"total_count\":3,\"jobs\":[" + String.join(",", jobs) + "]}")));
        workflowAtHead(repo);
    }

    private void workflowAtHead(String repo) {
        forge.stubFor(get(urlEqualTo(repo + "/actions/runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":1,"event":"push","head_sha":"%s","repository":{"full_name":"%s"},
                "path":".github/workflows/test.yml"}
                """.formatted(HEAD, scope))));
        byte[] bytes = DEFINITION.getBytes(StandardCharsets.UTF_8);
        forge.stubFor(get(urlEqualTo(repo + "/contents/.github/workflows/test.yml?ref=" + HEAD))
                .withHeader("Authorization", equalTo("Bearer TEST-reviewer-secret")).willReturn(okJson("""
                {"type":"file","path":".github/workflows/test.yml","size":%d,"encoding":"base64","content":"%s"}
                """.formatted(bytes.length, Base64.getEncoder().encodeToString(bytes)))));
    }

    /** A restarted observer has empty process caches. Its stores and provider adapters remain real. */
    WorkReview freshObserver() {
        return freshObserver(observer);
    }

    static WorkReview freshObserver(WorkReview observer) {
        var original = ClientProxy.unwrap(observer);
        var fresh = new WorkReview();
        fresh.dataSource = original.dataSource;
        fresh.store = original.store;
        fresh.transitions = original.transitions;
        fresh.landTransitions = original.landTransitions;
        fresh.sources = original.sources;
        fresh.policies = original.policies;
        fresh.reviews = original.reviews;
        fresh.accounts = original.accounts;
        fresh.clients = original.clients;
        fresh.requests = original.requests;
        fresh.branches = original.branches;
        fresh.reviewFixes = original.reviewFixes;
        fresh.fixFindings = original.fixFindings;
        fresh.fixRows = original.fixRows;
        fresh.rounds = original.rounds;
        fresh.lifecycle = original.lifecycle;
        fresh.reruns = original.reruns;
        fresh.statuses = original.statuses;
        fresh.checkRepairs = original.checkRepairs;
        fresh.checkQueue = original.checkQueue;
        return fresh;
    }

    /** The real repairs with another reader of the failed checks. */
    WorkReviewCheckRepairs repairsReading(WorkReviewChecks checks) {
        var original = ClientProxy.unwrap(checkRepairs);
        var repairs = new WorkReviewCheckRepairs();
        repairs.store = original.store;
        repairs.transitions = original.transitions;
        repairs.sources = original.sources;
        repairs.statuses = original.statuses;
        repairs.reviewFixes = original.reviewFixes;
        repairs.models = original.models;
        repairs.checks = checks;
        repairs.rounds = original.rounds;
        repairs.lifecycle = original.lifecycle;
        repairs.gate = original.gate;
        return repairs;
    }
}
