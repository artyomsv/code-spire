package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewCheckHandoffIT extends WorkReviewFixFixture {
    @Inject WorkItemRunBridge bridge;
    @Inject WorkCheckHandoffs handoffs;

    private static final WorkReviewFixRows.Base CLEAN = new WorkReviewFixRows.Base("release/next", "7".repeat(40), false);
    private static final WorkReviewChecks.Evidence READY = new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.READY,
            List.of(new WorkReviewFixPrompt.Target(1, "check:1", "BLOCKER", "TEST-job", "TEST-private-error", null, true)));

    // Seed the locked decision directly, independently of the observer that identifies a checks-failed skip.
    private WorkItemTransitions.Outcome decide(String id, WorkReviewChecks.Evidence evidence) {
        return decide(id, evidence, null);
    }

    private WorkItemTransitions.Outcome decide(String id, WorkReviewChecks.Evidence evidence, WorkReviewFixRows.Base base) {
        var repo = sources.get(source).orElseThrow().repository();
        return transitions.underLock(id, (c, history, item) -> {
            String reviewId = ReviewIds.reviewId(repo, item.progress().execution().pullRequest().number());
            WorkReviewFixRows.lock(c, reviewId);
            return fixes.checks(c, history, new WorkReviewCheckRepair(reviewId, evidence, false, base,
                    WorkReviewCheckRepair.Cause.CHECKS_FAILED));
        });
    }

    @Test void anUnknownCheckPreventsAnExternalOnlyDecisionAndKeepsTheLogNotice() throws Exception {
        String id = delivered(61);
        var external = new WorkReviewFixPrompt.Target(1, "check:1", "BLOCKER", CheckDiagnostics.UNNAMED,
                "TEST-private", null, true, CheckCause.RUNNER_LOST);
        var unknown = new WorkReviewFixPrompt.Target(2, "check:2", "BLOCKER", "TEST-other", "TEST-private", null, true);
        CheckLogNotice logs = new CheckLogNotice(HEAD, 256, 2, 1, null);
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.UNLOCATED, List.of(external, unknown), logs));
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        assertEquals(logs, fixResource.get(id).logNotice());
        assertEquals(List.of(new WorkCheckHandoffs.Check(1, "Check 1", CheckCause.RUNNER_LOST),
                new WorkCheckHandoffs.Check(2, "TEST-other", CheckCause.UNKNOWN)), handoffs.find(store.load(id)));
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.INSUFFICIENT, List.of(external)));
        handedAtReview(id, "review_fix_checks_insufficient", HEAD);
        assertEquals(logs, fixResource.get(id).logNotice());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }

    @Test void cleanPinReachesTheWorkspaceWithOnlyTheCheckTarget() throws Exception {
        String id = delivered(61);
        decide(id, READY, CLEAN);
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
        assertEquals("1", batchColumn(id, 1, "target_count"));
        assertEquals("f", batchColumn(id, 1, "repairs_conflict"));
        var fix = dispatchedFix();
        assertEquals(HEAD, fix.execution().baseCommit());
        assertEquals(CLEAN.branch(), fix.execution().protectedBranch());
        assertEquals(CLEAN.tip(), fix.mergedBaseTip());
        String prompt = fix.execution().prompt();
        assertTrue(prompt.contains(MergedBasePrompt.of(HEAD, CLEAN.tip()).strip()));
        assertTrue(prompt.contains("T1 [blocking check]"));
        assertFalse(prompt.contains("[blocking conflict]"));
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 1L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST reason"))));
        handedAtReview(id, "review_fix_checks_left", HEAD);
    }

    @Test void aCleanPinAloneIsNoRepairTarget() throws Exception {
        String id = delivered(61);
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.INSUFFICIENT), CLEAN);
        handedAtReview(id, "review_fix_checks_insufficient", HEAD);
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }

    @Test void cleanCheckLimitUsesTheItemReason() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM);
        decide(id, READY, CLEAN);
        handedAtReview(id, "review_fix_item_limit_reached", HEAD);
    }

    @Test void checksThatNameNoPlaceAreToldApartFromChecksThatCannotBeRead() throws Exception {
        String id = delivered(61);
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.UNLOCATED));
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        assertTrue(fixResource.get(id).stoppable());
    }

    @Test void aLogOverTheLimitIsShownOnTheItemUntilAReadFits() throws Exception {
        String id = delivered(61);
        CheckLogNotice notice = new CheckLogNotice(HEAD, 256, 7, 2, 1_861_737L);
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.UNLOCATED, List.of(), notice));
        assertEquals(notice, fixResource.get(id).logNotice());
        CheckLogNotice unknown = new CheckLogNotice(HEAD, 512, 7, 1, null);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.UNLOCATED, List.of(), unknown));
        assertEquals(unknown, fixResource.get(id).logNotice());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.INSUFFICIENT));
        assertEquals(unknown, fixResource.get(id).logNotice(), "no log was fetched, so nothing new is known");
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        CheckLogNotice fits = new CheckLogNotice(HEAD, 512, 7, 0, null);
        decide(id, new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.UNLOCATED, List.of(), fits));
        assertNull(fixResource.get(id).logNotice());
    }

    @Test void insufficientEvidenceKeepsTheDeliveryWithoutStartingABatch() throws Exception {
        String id = delivered(61);
        var before = store.load(id).progress();
        int commands = heldCommands.size();
        WorkReviewChecks.Evidence evidence = new WorkReviewChecksTest.SharedLog(null).read();
        assertEquals(WorkReviewChecks.Outcome.INSUFFICIENT, evidence.outcome());
        decide(id, evidence);
        handedAtReview(id, "review_fix_checks_insufficient", HEAD);
        dispatcher.drain();
        assertEquals(commands, heldCommands.size());
        assertEquals(before.finish(0, 0, 0), store.load(id).progress());
        assertTrue(fixResource.get(id).rounds().isEmpty());
        assertTrue(fixResource.get(id).stoppable());
        assertEquals(200, stop(id).status());
        stoppedByTheOperator(id);
    }

    @Test void aLimitClosesThePreviousPushAndNamesTheLimitWithoutDispatch() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        var fix = firstBatch(id);
        pushed(id, fix, built(id, fix, FIXED));
        int commands = heldCommands.size();
        assertEquals("maxRepairsPerItem", decide(id, READY).detail());
        handedAtReview(id, "review_fix_item_limit_reached", FIXED);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals("maxRepairsPerItem", batchColumn(id, 2, "note"));
        assertEquals("checks", batchColumn(id, 2, "target_kind"));
        assertEquals("handed", batchColumn(id, 2, "state"));
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        assertEquals("maxRepairsPerItem", decide(id, READY).detail());
        assertEquals(3, fixResource.get(id).rounds().size());
        assertTrue(fixResource.get(id).rounds().get(1).superseded());
        dispatcher.drain();
        assertEquals(commands, heldCommands.size());
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(WorkProgress.REPAIRS_PER_ITEM, store.load(id).progress().repairs());
    }

    @Test void unresolvedCheckHoldsTheCheckpointAndChargesUnknownUsageOnce() throws Exception {
        String id = delivered(61);
        var before = store.load(id).progress();
        decide(id, READY);
        var fix = dispatchedFix();
        int checks = verifies.size(), pushes = publications.size();
        var ready = new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), null, 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST-private-reason")));
        runs.apply(ready);
        assertTrue(bridge.accept(ready));
        handedAtReview(id, "review_fix_checks_left", HEAD);
        var after = store.load(id).progress();
        assertEquals(before.execution(), after.execution());
        assertEquals(before.calls() + 1, after.calls());
        assertEquals(before.wallSeconds() + 9, after.wallSeconds());
        assertTrue(after.usageUnknown());
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals("review_fix_checks_left", batchColumn(id, 1, "reason"));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", fix.runId()));
        assertEquals("TEST-private-reason", reviewFixes.list(id, store.load(id).generation()).getFirst().left().getFirst().reason());
        assertFalse(fixResource.get(id).toString().contains("TEST-private"));
        execute("UPDATE work_run_effect SET ready_processed=false WHERE run_id=?", fix.runId());
        bridge.apply(fix.runId());
        assertEquals(after, store.load(id).progress());
        assertEquals(checks, verifies.size());
        assertEquals(pushes, publications.size());
    }

    @Test void aRepairWithoutItsReportIsChargedAndNeverPublished() throws Exception {
        String id = delivered(61);
        decide(id, READY);
        var fix = dispatchedFix();
        int checks = verifies.size(), pushes = publications.size();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 1L), 9));
        handedAtReview(id, "review_fix_checks_unreported", HEAD);
        assertEquals(2, store.load(id).progress().calls());
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals("review_fix_checks_unreported", batchColumn(id, 1, "reason"));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", fix.runId()));
        assertEquals(checks, verifies.size());
        assertEquals(pushes, publications.size());
        assertTrue(fixResource.get(id).stoppable());
    }

    @Test void aRepairWhoseReportWasNotReadWholeIsNeverPublished() throws Exception {
        neverPublished(new StepSummary(List.of(), List.of(), List.of(), true));
    }

    @Test void aNumberOutsideTheStoredCheckBatchCannotAuthorizeAPush() throws Exception {
        neverPublished(new StepSummary(List.of(), List.of(), List.of("LEFT T2: TEST omitted summary")));
    }

    @Test void aRepairThatLeftAnUnclearCheckIsNeverPublished() throws Exception {
        neverPublished(new StepSummary(List.of(), List.of(), List.of("LEFT: TEST the only check")));
    }

    private void neverPublished(StepSummary report) throws Exception {
        String id = delivered(61);
        decide(id, READY);
        var fix = dispatchedFix();
        int checks = verifies.size(), pushes = publications.size();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 1L), 9)
                .withStepSummary(report));
        handedAtReview(id, "review_fix_checks_unreported", HEAD);
        assertEquals(checks, verifies.size());
        assertEquals(pushes, publications.size());
    }

    @Test void aFindingsFixWithoutAReportIsStillDelivered() throws Exception {
        String id = delivered(61);
        var fix = firstBatch(id);
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 1L), 9));
        assertEquals("verify", store.load(id).phase());
    }

    @Test void bareLeftOnAnEmptyRepairStillIdentifiesTheUnresolvedCheck() throws Exception {
        String id = delivered(61);
        decide(id, READY);
        var fix = dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), HEAD, List.of(), Map.of("INPUT", 1L), 9)
                .withEmpty(true).withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1"))));
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(1, fixResource.get(id).rounds().getFirst().left().getFirst().number());
    }

    @Test void cancelledRepairStopsBeforePublication() throws Exception {
        failed("CANCELLED", "review_fix_stopped");
    }

    @Test void failedRepairCannotBeRedispatchedOnRecheck() throws Exception {
        failed("AGENT_FAILED", "review_fix_run_failed");
    }

    @Test void aNewBaseDoesNotGiveFailedChecksAnotherRound() throws Exception {
        failed("AGENT_FAILED", "review_fix_run_failed", CLEAN);
    }

    private void failed(String cause, String reason) throws Exception {
        failed(cause, reason, null);
    }

    private void failed(String cause, String reason, WorkReviewFixRows.Base base) throws Exception {
        String id = delivered(61);
        var before = store.load(id).progress();
        decide(id, READY, base);
        var fix = dispatchedFix();
        int pushes = publications.size(), commands = heldCommands.size();
        var failure = new RunResult.RunFailed(fix.runId(), cause, "TEST-private", false, Map.of("INPUT", 1L), List.of());
        saga.on(failure);
        saga.on(failure);
        handedAtReview(id, reason, HEAD);
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals(reason, batchColumn(id, 1, "reason"));
        assertEquals(before.calls() + 1, store.load(id).progress().calls());
        assertEquals(before.execution(), store.load(id).progress().execution());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        var moved = base == null ? null : new WorkReviewFixRows.Base(base.branch(), "8".repeat(40), false);
        assertEquals("review_fix_already_made", decide(id, READY, moved).reason());
        handedAtReview(id, "review_fix_already_made", HEAD);
        dispatcher.drain();
        assertEquals(commands, heldCommands.size());
        assertEquals(pushes, publications.size());
        assertEquals(200, stop(id).status());
        stoppedByTheOperator(id);
    }
}
