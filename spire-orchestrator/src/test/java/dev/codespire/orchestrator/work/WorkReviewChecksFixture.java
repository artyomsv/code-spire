package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.EventStore;
import dev.codespire.contract.review.Finding;
import io.quarkus.arc.ClientProxy;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import jakarta.inject.Inject;
import static com.github.tomakehurst.wiremock.client.WireMock.*;

abstract class WorkReviewChecksFixture extends WorkReviewFixFixture {
    private int round;
    @Inject EventStore events;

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

    void red(String head) {
        String commit = "/repos/" + scope + "/commits/" + head;
        forge.stubFor(get(urlPathEqualTo(commit + "/check-runs"))
                .withHeader("Authorization", equalTo("Bearer TEST-reviewer-secret")).willReturn(okJson("""
                {"check_runs":[
                  {"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                   "details_url":"https://example.invalid/actions/runs/1/job/11"},
                  {"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                   "details_url":"https://example.invalid/actions/runs/1/job/12"},
                  {"name":"TEST-passing","status":"completed","conclusion":"success"},
                  {"name":"TEST-retried","status":"completed","conclusion":"success"},
                  {"name":"TEST-retried","status":"completed","conclusion":"failure"}]}
                """)));
        forge.stubFor(get(urlPathEqualTo(commit + "/status")).willReturn(okJson("""
                {"statuses":[{"context":"TEST-legacy","state":"error"}]}
                """)));
        String jobs = "/repos/" + scope + "/actions/jobs/";
        forge.stubFor(get(urlEqualTo(jobs + "11/logs")).willReturn(ok("src/Main.ts:7 error TS9999: wrong type TEST-reviewer-secret")));
        forge.stubFor(get(urlEqualTo(jobs + "12/logs")).willReturn(ok("PriceTest > roundsUp FAILED")));
    }

    void failedChecks(String id) throws Exception {
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(store.load(id).progress().execution().head());
    }

    /** A restarted observer has empty process caches. Its stores and provider adapters remain real. */
    WorkReview freshObserver() {
        var original = ClientProxy.unwrap(observer);
        var fresh = new WorkReview();
        fresh.dataSource = original.dataSource;
        fresh.store = original.store;
        fresh.transitions = original.transitions;
        fresh.landTransitions = original.landTransitions;
        fresh.sources = original.sources;
        fresh.policies = original.policies;
        fresh.reviews = original.reviews;
        fresh.encryption = original.encryption;
        fresh.mapper = original.mapper;
        fresh.accounts = original.accounts;
        fresh.clients = original.clients;
        fresh.repositoryAccounts = original.repositoryAccounts;
        fresh.repositories = original.repositories;
        fresh.runs = original.runs;
        fresh.reviewFixes = original.reviewFixes;
        fresh.fixFindings = original.fixFindings;
        fresh.fixRows = original.fixRows;
        fresh.rounds = original.rounds;
        fresh.lifecycle = original.lifecycle;
        fresh.checks = original.checks;
        fresh.models = original.models;
        return fresh;
    }
}
