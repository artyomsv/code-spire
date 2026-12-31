package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewCheckLoopIT extends WorkReviewChecksFixture {
    private boolean noCommands;

    @Override WorkPreparation preparation(String actor) {
        var p = super.preparation(actor);
        if (!noCommands) return p;
        return new WorkPreparation(p.specification(), p.plan(), p.baseBranch(), p.baseCommit(), p.harness(),
                p.model(), actor, WorkPreparation.VERIFY_BINDING, null, null, List.of(), 60);
    }

    @Override UUID verifyPassed(String id) {
        if (!noCommands) return super.verifyPassed(id);
        verifier.drain();
        var item = store.load(id);
        assertEquals("deliver", item.phase(), item.reason());
        assertTrue(item.progress().execution().acceptance().byPolicy());
        assertTrue(verifies.isEmpty());
        return item.progress().attemptId();
    }

    @Test void onlyTheClearReviewAfterTheRepairOpensLandEvenOnReplay() throws Exception {
        noCommands = true;
        String id = delivered(61);
        Loop loop = checkRepairOfAFailedPush(id);
        pushedOnceEvenOnReplay(id, loop.repair());

        reviewedAt(id, SECOND);
        freshObserver().advance(id);
        observer.advance(id);
        dispatcher.drain();
        landGateOpened(id);
        threeRunsAndPushes(id, loop);
        var rounds = fixResource.get(id).rounds();
        assertEquals(2, rounds.size());
        findingsRound(rounds.getFirst(), loop);
        checksRound(rounds.getLast(), loop);
    }

    @Test void anAcceptedBuildOfTheFactoryLandsWithoutChecksOfTheForge() throws Exception {
        noCommands = true;
        String id = delivered(61);
        reviewedAt(id, HEAD);
        observer.advance(id);
        assertTrue(store.load(id).progress().execution().acceptance().byPolicy());
        openAt(HEAD, "clean", null);
        approve(id);
        merge(merged());
        branchAt(HEAD, 204);
        land.drain();
        landed(id);
    }

    @Test void theAcceptanceDoesNotMoveToAPersonsCommit() throws Exception {
        noCommands = true;
        String id = personsCommitAtLandGate();
        assertNull(store.load(id).progress().execution().acceptance());
        checks(MOVED, null);
        WorkGate gate = store.load(id).gate();
        assertEquals("land_checks_required",
                transitions.answer(gate.id(), gate.version(), "TEST-land", true, null, "TEST-land-admin").reason());
    }

    /** A findings batch whose push failed CI, and the check repair that followed. */
    private record Loop(UUID firstId, RunCommand.ExecuteWorkRun first, UUID repairId, RunCommand.ExecuteWorkRun repair) {}

    private Loop checkRepairOfAFailedPush(String id) throws Exception {
        var firstId = store.load(id).progress().attemptId();
        var first = firstBatch(id);
        var firstPermit = pushed(id, first, built(id, first, FIXED));
        assertEquals(HEAD, firstPermit.permit().expectedRemoteHead());
        assertEquals(FIXED, firstPermit.permit().head());
        var repairId = store.load(id).progress().attemptId();
        observer.advance(id); // Ask for review before its skip arrives.
        failedChecks(id);
        observer.advance(id);
        observer.advance(id);
        var repair = dispatchedFix();
        assertEquals(first.execution().branch(), repair.execution().branch());
        assertEquals(FIXED, repair.execution().baseCommit());
        assertTrue(repair.execution().prompt().contains("TS9999"));
        assertFalse(repair.execution().prompt().contains("TEST unresolved blocker"));
        return new Loop(firstId, first, repairId, repair);
    }

    private void pushedOnceEvenOnReplay(String id, RunCommand.ExecuteWorkRun repair) throws Exception {
        var ready = new RunResult.RunWorkReady(repair.runId(), repair.work(), SECOND,
                List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of()));
        saga.on(ready);
        saga.on(ready);
        UUID attempt = verifyPassed(id);
        var permit = pushed(id, repair, attempt);
        assertEquals(FIXED, permit.permit().expectedRemoteHead());
        assertEquals(SECOND, permit.permit().head());
        saga.on(new RunResult.RunFinished(repair.runId(), "refs/heads/" + repair.execution().branch(),
                List.of("TEST-file"), List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
        observer.advance(id);
        freshObserver().advance(id);
        assertEquals("review", store.load(id).phase());
        assertEquals("fixing", batchColumn(id, 2, "state"));
        forge.verify(2, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
    }

    private void landGateOpened(String id) {
        var item = store.load(id);
        assertEquals("land", item.phase());
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals(SECOND, item.gate().artifact());
        assertEquals(3, item.progress().calls());
        assertEquals(27, item.progress().wallSeconds());
        assertEquals(1, item.progress().runs());
        assertEquals(2, item.progress().repairs());
    }

    private void threeRunsAndPushes(String id, Loop loop) throws Exception {
        assertEquals(3, runCount(id));
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", loop.repair().runId()));
        assertEquals(3, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND state='delivered'", id));
        assertEquals(3, heldCommands.size());
        assertEquals(3, publications.size());
        var facts = WorkItemTransitions.facts(store.history(id));
        assertEquals(3, facts.stream().filter(e -> "VERIFY_SKIPPED".equals(e.milestone())).count());
        assertEquals(List.of(loop.firstId(), loop.repairId()), facts.stream()
                .filter(e -> WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(e.milestone()))
                .map(e -> e.progress().attemptId()).toList());
    }

    private static void findingsRound(WorkReviewFixResource.Round findings, Loop loop) {
        assertEquals(loop.firstId().toString(), findings.id());
        assertEquals("findings", findings.targetKind());
        assertEquals(HEAD, findings.reviewedHead());
        assertEquals(FIXED, findings.fixedHead());
        assertEquals("ci_failed", findings.state());
        assertNull(findings.stillOpen());
        assertEquals(loop.first().runId(), findings.runId());
        assertEquals("UNVERIFIED", findings.verification());
    }

    private static void checksRound(WorkReviewFixResource.Round checks, Loop loop) {
        assertEquals(loop.repairId().toString(), checks.id());
        assertEquals("checks", checks.targetKind());
        assertEquals(FIXED, checks.reviewedHead());
        assertEquals(SECOND, checks.fixedHead());
        assertEquals("done", checks.state());
        assertNull(checks.stillOpen(), "a review does not say which failed checks are left");
        assertEquals(loop.repair().runId(), checks.runId());
        assertEquals("UNVERIFIED", checks.verification());
    }

    /** @return {@code id} */
    private String pushedCheckRepair(String id) throws Exception {
        failedChecks(id);
        observer.advance(id);
        var repair = dispatchedFix();
        pushed(id, repair, built(id, repair, FIXED));
        assertEquals(2, verifies.size());
        assertEquals(CHECKS, verifies.getLast().commands());
        assertEquals(repair.runId(), verifies.getLast().runId());
        assertEquals("PASSED", fixResource.get(id).rounds().getFirst().verification());
        return id;
    }

    @Test void aSecondFailedHeadHasItsOwnLeaseAndBatch() throws Exception {
        String id = pushedCheckRepair(delivered(61));
        failedChecks(id);
        observer.advance(id);
        var next = dispatchedFix();
        assertEquals(FIXED, next.execution().baseCommit());
        assertEquals(FIXED, pushed(id, next, built(id, next, SECOND)).permit().expectedRemoteHead());
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertNull(batchColumn(id, 1, "still_open"));
        assertEquals("checks", batchColumn(id, 2, "target_kind"));
        assertEquals(3, publications.size());
    }

    @Test void aSecondFailureAtTheLimitClosesTheCheckRoundWithoutAnotherRun() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        pushedCheckRepair(id);
        failedChecks(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_item_limit_reached", FIXED);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals("maxRepairsPerItem", batchColumn(id, 2, "note"));
        assertEquals("handed", batchColumn(id, 2, "state"));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(2, store.load(id).progress().calls());
    }

    @Test void postedBlockersReturnToFindings() throws Exception {
        String id = pushedCheckRepair(delivered(61));
        reviewedAt(id, FIXED, blocker("TEST new defect"));
        observer.advance(id);
        var next = dispatchedFix();
        assertEquals("done", batchColumn(id, 1, "state"));
        assertEquals("findings", batchColumn(id, 2, "target_kind"));
        assertTrue(next.execution().prompt().contains("TEST new defect"));
        assertFalse(next.execution().prompt().contains("TS9999"));
    }

    @Test void failureWithoutDiagnosticsEndsThePreviousRoundWithoutSpendingARun() throws Exception {
        String id = pushedCheckRepair(delivered(61));
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        checks(FIXED, null);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/commits/" + FIXED + "/status"))
                .willReturn(okJson("{\"statuses\":[{\"context\":\"TEST-ci\",\"state\":\"failure\"}]}")));
        gateReads(FIXED);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", FIXED);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals(2, runCount(id));
        assertTrue(fixResource.get(id).stoppable());
    }

    @Test void bothShardsRepairedCanPublishWithoutASeparateSummaryTarget() throws Exception {
        String id = delivered(61);
        failedShardsWithUnreadableJobs(id);
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals("2", batchColumn(id, 1, "target_count"));
        String prompt = fix.execution().prompt();
        assertTrue(prompt.contains("PriceTest FAILED"));
        assertTrue(prompt.contains("OrderTest FAILED"));
        assertFalse(prompt.contains("T3 [blocking check]"));
        assertFalse(prompt.contains("TEST-types"));
        for (int job = 11; job <= 13; job++) {
            forge.verify(1, getRequestedFor(urlEqualTo("/repos/" + scope + "/actions/jobs/" + job + "/logs")));
            forge.verify(1, getRequestedFor(urlEqualTo("/repos/" + scope + "/check-runs/" + (job + 100)
                    + "/annotations?per_page=100")));
        }
        assertEquals(HEAD, pushed(id, fix, built(id, fix, FIXED)).permit().expectedRemoteHead());
        assertEquals(2, publications.size());
    }

    @Test void aLeftShardStillHoldsTheRenumberedBatch() throws Exception {
        String id = delivered(61);
        failedShardsWithUnreadableJobs(id);
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals("2", batchColumn(id, 1, "target_count"));
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T2: TEST second shard"))));
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(2, fixResource.get(id).rounds().getFirst().left().getFirst().number());
        assertEquals(1, publications.size());
        assertEquals(1, verifies.size());
    }

    @Test void aLeftCheckNeverReachesVerifyOrPublication() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        observer.advance(id);
        var fix = dispatchedFix();
        var ready = new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T2: TEST cannot repair")));
        saga.on(ready);
        saga.on(ready);
        verifier.drain();
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals(2, store.load(id).progress().calls());
        assertEquals(1, verifies.size());
        assertEquals(1, publications.size());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND run_id=?", id, fix.runId()));
        assertTrue(fixResource.get(id).stoppable());
    }
}
