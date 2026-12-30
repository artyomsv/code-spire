package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.List;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewChecksIT extends WorkCheckRerunFixture {
    @Test void onlyTheRemainingJobOfTheNewAttemptReachesTheBatch() throws Exception {
        String id = rerunningPair();
        String actions = "/repos/" + scope + "/actions/";
        freshObserver().advance(id);
        runsAgain(id);
        forge.stubFor(get(urlEqualTo(actions + "runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"completed","conclusion":"failure"}""")));
        freshObserver().advance(id);
        runsAgain(id);
        forge.verify(0, getRequestedFor(urlPathMatching(actions + "jobs/.*/logs")));

        onlyUnitStillFails();
        freshObserver().advance(id);
        assertEquals("1", batchColumn(id, 1, "target_count"));
        String prompt = dispatchedFix().execution().prompt();
        assertTrue(prompt.contains("TEST-unit\nPriceTest FAILED"));
        assertFalse(prompt.contains("TEST-types"));
        assertFalse(prompt.contains("OldTest"));
        assertFalse(prompt.contains("TS9999"));
        assertFalse(prompt.contains("TEST-optional"));
        assertEquals(1, store.load(id).progress().repairs());
        sent(1);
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
        assertTrue(prompt.contains("TEST-types\nsrc/Main.ts:7 error TS9999\n"));
        assertTrue(prompt.contains("TEST-unit\nPriceTest FAILED"));
        assertTrue(prompt.contains(CheckDiagnostics.UNNAMED + "\n" + CheckDiagnostics.UNAVAILABLE));
        assertTrue(prompt.contains("LEFT T<n>:"));
        assertFalse(prompt.contains("TEST-private-value"));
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
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(2, store.load(id).progress().repairs());
    }

    @Test void exhaustedLimitClosesThePushWithoutStartingAnotherRun() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        red(FIXED);
        observer.advance(id);
        handedAtReview(id, "review_fix_item_limit_reached", FIXED);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals("maxRepairsPerItem", batchColumn(id, 2, "note"));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
    }

    /** The gate waits for the required checks only: an optional failure beside them is not the item's to repair. */
    @Test void onlyTheChecksTheGateHoldsAreRepaired() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        requires("TEST-unit");
        observer.advance(id);
        String prompt = dispatchedFix().execution().prompt();
        assertTrue(prompt.contains("PriceTest FAILED"));
        assertFalse(prompt.contains("TS9999"));
        assertFalse(prompt.contains("TEST-legacy"));
    }

    /** Both checks are named TEST-unit; the branch pins the one of app 15368. */
    @Test void aFailedCheckOfAnotherAppWithTheSameNameIsNotRepaired() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        checkRuns(HEAD, """
                {"id":12,"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"id":15368,"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"},
                {"id":11,"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"id":7,"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/11"}""");
        requires("TEST-unit", 15368);
        observer.advance(id);
        String prompt = dispatchedFix().execution().prompt();
        assertTrue(prompt.contains("T1 [blocking check]"));
        assertTrue(prompt.contains("PriceTest FAILED"));
        assertFalse(prompt.contains("T2 [blocking check]"));
        assertFalse(prompt.contains("TS9999"));
    }

    @Test void oneCheckThatStillRunsHoldsTheWholeBatch() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        checkRuns(HEAD, """
                {"id":12,"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"},
                {"id":11,"name":"TEST-types","status":"in_progress","conclusion":null,"app":{"slug":"github-actions"}}""");
        observer.advance(id);
        untouched(id);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404})
    void aReviewerThatMayNoLongerReadTheChecksHandsTheItemOver(int refusal) throws Exception {
        String id = delivered(61);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        failedChecks(id);
        checkRunsAnswer(FIXED, refusal);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_insufficient", FIXED);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
    }

    @Test void aCheckListLongerThanOneReadHandsTheItemOver() throws Exception {
        String id = delivered(61);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        failedChecks(id);
        moreStatusesThanOnePage(FIXED);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_insufficient", FIXED);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
    }

    @Test void aForgeFaultIsReadAgain() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        checkRunsAnswer(HEAD, 502);
        observer.advance(id);
        untouched(id);
        red(HEAD);
        freshObserver().advance(id);
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
    }

    @Test void requiredChecksThatPassLeaveTheSkipToItsOwnSweep() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        requires("TEST-passing");
        observer.advance(id);
        untouched(id);
        noRepairDiagnostics();
    }

    @Test void aPullRequestClosedOnTheForgeIsNotRepaired() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson("closed", false, HEAD, "unknown", null))));
        observer.advance(id);
        untouched(id);
    }

    @Test void aPolicyChangedBeforeTheSweepStartsNothing() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        saveCeiling("suggest");
        observer.advance(id);
        untouched(id);
    }

    private void untouched(String id) {
        var item = store.load(id);
        assertEquals("review", item.phase());
        assertEquals("active", item.workflowStatus());
        assertTrue(fixResource.get(id).rounds().isEmpty());
        assertEquals(1, item.progress().runs());
        assertEquals(0, item.progress().repairs());
        assertEquals(1, heldCommands.size());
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
        dispatchedFix();
        assertEquals(List.of(manual), withdrawn, "its command may still be on the topic");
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

    @Test void aMissingRequiredCheckStillHoldsTheGateWithoutReadingRepairDiagnostics() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        requires("TEST-types", "TEST-missing");
        observer.advance(id);
        untouched(id);
        noRepairDiagnostics(11);
    }

    private void noRepairDiagnostics(int... failedGateChecks) {
        // The gate lists /actions/runs to check whether a cancelled run was superseded.
        forge.verify(0, getRequestedFor(urlPathMatching("/repos/" + scope + "/actions/jobs/.*")));
        forge.verify(0, getRequestedFor(urlPathMatching("/repos/" + scope + "/actions/runs/.*")));
        // The REST gate summarizes each counted failure even when a missing check keeps the gate pending.
        String checks = "/repos/" + scope + "/check-runs/";
        forge.verify(failedGateChecks.length, getRequestedFor(urlPathMatching(checks + ".*")));
        for (int check : failedGateChecks) {
            forge.verify(1, getRequestedFor(urlEqualTo(checks + check + "/annotations?per_page=5")));
        }
    }
}
