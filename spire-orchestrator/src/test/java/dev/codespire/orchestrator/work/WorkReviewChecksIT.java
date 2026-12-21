package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.EventStore;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewChecksIT extends WorkReviewFixFixture {
    @Inject EventStore events;

    @AfterEach void removeReviewStream() throws Exception {
        if (review != null) execute("DELETE FROM event_log WHERE stream_id=?", review);
    }

    // No verdict, label, or findings are posted. Retain any previous findings on the projection.
    private void skipped(String id, String reason) throws Exception {
        var execution = store.load(id).progress().execution();
        var repo = sources.get(source).orElseThrow().repository();
        var run = runs.find(execution.runId()).orElseThrow();
        review = ReviewIds.reviewId(repo, execution.pullRequest().number());
        reviews.claimRepository(review, repository, repo, 901);
        reviews.registerRunHeader(new ReviewProjection.RunHeader(review, 1, repo, 901, "TEST work", "TEST author",
                "900123", run.branch(), run.baseBranch(), execution.head(), execution.pullRequest().url(), "github"));
        reviews.setPrState(review, "OPEN");
        var cancellation = EventEnvelope.domain(review, 1, review, null, new DomainEvent.ReviewCancelled(reason));
        events.append(review, 0, List.of(
                EventEnvelope.domain(review, 0, review, null, new DomainEvent.ReviewRequested(execution.head(), "TEST")),
                cancellation));
        domain.on(cancellation);
        if (!ChecksWaitStatus.CHECKS_FAILED.equals(reason))
            reviews.updateStatus(review, ChecksWaitStatus.SKIPPED); // Simulate a stale projection.
        execute("""
                INSERT INTO review_checks_wait(review_id,repository_id,head_commit,round,untrusted,state,waiting_since,next_read_at)
                SELECT review_id,repository_id,commit_sha,run_round,false,'skipped',now(),now()+interval '1 hour'
                FROM review_status WHERE review_id=?
                """, review);
    }

    private void red(String head) {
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

    @Test void encryptedCheckBatchReachesTheActualBuildCommand() throws Exception {
        String id = delivered(61);
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(HEAD);
        observer.advance(id);
        observer.advance(id);
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
        assertEquals(1, fixResource.get(id).rounds().size());
        assertFalse(batchColumn(id, 1, "encode(targets,'escape')").contains("TS9999"));
        assertNull(batchColumn(id, 1, "note"));
        assertFalse(store.history(id).toString().contains("TS9999"));
        assertFalse(fixResource.get(id).toString().contains("TS9999"));
        var run = dispatchedFix().execution();
        assertEquals(HEAD, run.baseCommit());
        String prompt = run.prompt();
        assertTrue(prompt.contains("TEST-types\nsrc/Main.ts:7 error TS9999: wrong type"));
        assertTrue(prompt.contains("TEST-unit\nPriceTest > roundsUp FAILED"));
        assertTrue(prompt.contains("TEST-legacy\n" + CheckDiagnostics.UNAVAILABLE));
        assertTrue(prompt.contains("LEFT T<n>:"));
        assertFalse(prompt.contains("TEST-passing"));
        assertFalse(prompt.contains("TEST-retried"));
        assertFalse(prompt.contains("TEST-reviewer-secret"));
        assertFalse(prompt.contains(WorkReviewFixPrompt.TARGETS_LABEL));
    }

    @Test void failedPushUsesChecksInsteadOfOldFindingsAndRequestsReviewAfterVerify() throws Exception {
        String id = delivered(61);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(FIXED);
        observer.advance(id);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        assertNull(batchColumn(id, 1, "still_open"));
        assertEquals("checks", batchColumn(id, 2, "target_kind"));
        var repair = dispatchedFix();
        assertEquals(first.execution().branch(), repair.execution().branch());
        assertEquals(FIXED, repair.execution().baseCommit());
        assertFalse(repair.execution().prompt().contains("TEST unresolved blocker"));
        assertTrue(repair.execution().prompt().contains("TS9999"));
        var permit = pushed(id, repair, built(id, repair, SECOND));
        assertEquals(FIXED, permit.permit().expectedRemoteHead());
        assertEquals(SECOND, permit.permit().head());
        assertEquals("review", store.load(id).phase());
        observer.advance(id);
        observer.advance(id);
        forge.verify(1, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
        assertEquals(3, store.load(id).progress().runs());
    }

    @Test void exhaustedLimitClosesThePushWithoutStartingAnotherRun() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(FIXED);
        observer.advance(id);
        handedAtReview(id, "review_fix_item_limit_reached", FIXED);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals("maxRunsPerItem", batchColumn(id, 2, "note"));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
    }

    @Test void approveKeepsItsWait() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        observer.advance(id);
        assertEquals("review_skipped", store.load(id).reason());
        assertEquals("active", store.load(id).workflowStatus());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }

    @Test void aSkippedProjectionCannotTurnAnOperatorCancellationIntoACheckFix() throws Exception {
        String id = delivered(61);
        skipped(id, "TEST-operator-stop");
        observer.advance(id);
        assertEquals("review_skipped", store.load(id).reason());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }

    @Test void aClosedPullRequestCannotStartARepair() throws Exception {
        String id = delivered(61);
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        reviews.setPrState(review, "CLOSED");
        observer.advance(id);
        assertEquals("review_skipped", store.load(id).reason());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }

    @Test void aLiveManualFixWinsUntilItsQueueEntryGoesStale() throws Exception {
        String id = delivered(61);
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(HEAD);
        String manual = queueManualFix();
        observer.advance(id);
        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING, store.load(id).reason());
        assertTrue(fixResource.get(id).rounds().isEmpty());
        queuedSince(manual, 31);
        observer.advance(id);
        assertEquals("failed", runs.find(manual).orElseThrow().status());
        assertEquals("build", store.load(id).phase());
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
    }

    @Test void aClaimedRevivalWinsEvenWhileTheProjectionStillSaysSkipped() throws Exception {
        String id = delivered(61);
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(HEAD);
        execute("UPDATE review_checks_wait SET state='reviving' WHERE review_id=?", review);
        observer.advance(id);
        assertEquals("review", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }
}
