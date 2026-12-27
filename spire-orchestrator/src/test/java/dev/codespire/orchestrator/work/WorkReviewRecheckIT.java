package dev.codespire.orchestrator.work;

<<<<<<< HEAD
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckIT extends WorkReviewChecksFixture {
    @Inject WorkPushAgain pushes;

    @Test void conflictGateStatusAloneAllowsOneReplacement() throws Exception {
        conflictGate(GateEvidence.STATUS);
    }

    @Test void conflictGateCauseAloneAllowsOneReplacement() throws Exception {
        conflictGate(GateEvidence.CAUSE);
    }

    private enum GateEvidence { STATUS, CAUSE }

    private void conflictGate(GateEvidence evidence) throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        conflicts(HEAD);
        observer.advance(id);
        var fix = dispatchedFix();
        RunResult failed = evidence == GateEvidence.STATUS
                ? new RunResult.RunFinished(fix.runId(), null, List.of("TEST-file"),
                    List.of(new RunResult.BlockedChange("TEST-file", "MODIFY")), Map.of("INPUT", 7L), false, List.of())
                : new RunResult.RunFailed(fix.runId(), "GATE_REFUSED", "TEST gate", false, Map.of("INPUT", 7L), List.of());
        saga.on(failed);
        var run = runs.find(fix.runId()).orElseThrow();
        assertEquals(evidence == GateEvidence.STATUS ? "push_gate_refused" : "failed", run.status());
        assertEquals(evidence == GateEvidence.STATUS ? null : "GATE_REFUSED", run.failureCause());
        freshObserver().advance(id);
        handedAtReview(id, evidence == GateEvidence.STATUS ? "review_fix_protected_paths" : "review_fix_conflict_run_failed", HEAD);
        assertNull(fixResource.get(id).pushAgain());
        assertEquals(1, fixResource.get(id).rounds().size());
        int revision = store.history(id).size();
        assertEquals(200, transitions.resume(id, revision, false).status());
        assertEquals(409, transitions.resume(id, revision, false).status());
        freshObserver().advance(id);
        observer.advance(id);
        var replacement = dispatchedFix();
        assertNotEquals(fix.runId(), replacement.runId());
        assertEquals(HEAD, replacement.execution().baseCommit());
        assertEquals(TIP, replacement.mergedBaseTip());
        var before = store.load(id);
        saga.on(failed);
        assertEquals(before, store.load(id));
        assertEquals(3, before.progress().runs());
        assertHistory(id, "conflict");
    }

    private dev.codespire.contract.event.RunPublicationParked park(String id) {
        var fix = heldCommands.getLast();
        var deliveryId = built(id, fix, FIXED);
        delivery.advance(deliveryId);
        var parked = new dev.codespire.contract.event.RunPublicationParked(fix.runId(), fix.work(), deliveryId, FIXED, HEAD, true);
        saga.on(parked);
        return parked;
    }

    private void assertHistory(String id, String kind) {
        var rounds = fixResource.get(id).rounds();
        assertEquals(2, rounds.size());
        assertTrue(rounds.getFirst().superseded());
        assertFalse(rounds.getLast().superseded());
        assertNotEquals(rounds.getFirst().id(), rounds.getLast().id());
        assertEquals(HEAD, rounds.getLast().reviewedHead());
        assertEquals(kind, rounds.getLast().targetKind());
        assertEquals("fixing", rounds.getLast().state());
    }

    @Test void findingsRecheckFencesTheOldPermitAndSurvivesRestartAndRedelivery() throws Exception {
        String id = delivered(61);
        firstBatch(id);
        var parked = park(id);
        var offer = fixResource.get(id).pushAgain();
        int sent = publications.size();
        var paid = store.load(id).progress();
        String manual = queueManualFix();
        assertEquals(409, transitions.resume(id, offer.revision(), false).status());
        runEnded(manual, "cancelled");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(() -> transitions.resume(id, offer.revision(), false).status());
            var two = pool.submit(() -> transitions.resume(id, offer.revision(), false).status());
            assertEquals(List.of(200, 409), java.util.stream.Stream.of(one.get(), two.get()).sorted().toList());
        }
        assertFalse(reviewFixes.fixingUnderLock(review));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
        assertEquals(409, pushes.push(id, offer, "TEST-admin").status());
        freshObserver().advance(id);
        observer.advance(id);
        var replacement = dispatchedFix();
        assertNotEquals(parked.runId(), replacement.runId());
        var active = store.load(id);
        saga.on(parked);
        delivery.advance(offer.parkedAttemptId());
        assertEquals(active, store.load(id));
        assertNull(fixResource.get(id).pushAgain());
        assertEquals(sent, publications.size());
        assertEquals(paid.runs() + 1, active.progress().runs());
        assertEquals(paid.costMillicents(), active.progress().costMillicents());
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", parked.runId()));
        assertHistory(id, "findings");
    }

    @Test void anEarlierDeliveredRoundCannotKeepOwnershipOfARetiredBuild() throws Exception {
        String id = delivered(61);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        reviewedAt(id, FIXED, blocker("TEST still open"));
        observer.advance(id);
        var second = dispatchedFix();
        var attempt = built(id, second, SECOND);
        delivery.advance(attempt);
        saga.on(new dev.codespire.contract.event.RunPublicationParked(second.runId(), second.work(), attempt, SECOND, FIXED, true));
        assertTrue(reviewFixes.fixingUnderLock(review));
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        assertFalse(reviewFixes.fixingUnderLock(review));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", second.runId()));
    }

    @Test void aNewConflictReplacesTheUnpublishedFindingsRound() throws Exception {
        String id = delivered(61);
        firstBatch(id);
        park(id);
        waitingOnConflict(id);
        conflicts(HEAD);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        assertHistory(id, "conflict");
        assertEquals(TIP, dispatchedFix().mergedBaseTip());
    }

    @Test void failedChecksAreReadAgainOnTheSameHead() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        observer.advance(id);
        dispatchedFix();
        park(id);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        observer.advance(id);
        assertHistory(id, "checks");
        assertEquals(HEAD, dispatchedFix().execution().baseCommit());
    }

    @Test void replacementCannotSpendBeyondTheItemLimit() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        firstBatch(id);
        park(id);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        handedAtReview(id, "review_fix_item_limit_reached", HEAD);
        assertEquals("maxRunsPerItem", batchColumn(id, 2, "note"));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
    }

    @Test void pushAndRecheckCannotBothConsumeOneRevision() throws Exception {
        String id = delivered(61);
        firstBatch(id);
        park(id);
        var offer = fixResource.get(id).pushAgain();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var push = pool.submit(() -> pushes.push(id, offer, "TEST-admin").status());
            var recheck = pool.submit(() -> transitions.resume(id, offer.revision(), false).status());
            boolean won = recheck.get() == 200;
            assertEquals(won ? 409 : 202, push.get().intValue());
            assertEquals(won, fixResource.get(id).rounds().getFirst().superseded());
            assertEquals(won ? 0 : 1, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND state='publishing'", id));
        }
    }

    @Test void aPushRecordedOnAFailedGateRunStillConsumesTheHead() throws Exception {
        String id = delivered(61);
        var fix = firstBatch(id);
        saga.on(new RunResult.RunFailed(fix.runId(), "GATE_REFUSED", "TEST gate", false, Map.of("INPUT", 7L), List.of()));
        execute("UPDATE factory_run SET pushed_ref='refs/heads/'||branch WHERE run_id=?", fix.runId());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        assertFalse(fixResource.get(id).rounds().getFirst().superseded());
        assertEquals(1, fixResource.get(id).rounds().size());
    }

    @Test void stopAndGenerationChangeFenceTheOldRecheck() throws Exception {
        String id = delivered(61);
        firstBatch(id);
        park(id);
        int revision = store.history(id).size();
        assertEquals(200, stop(id).status());
        assertEquals(409, transitions.resume(id, revision, false).status());
        transitions.underLock(id, (c, history, item) -> {
            store.appendDecision(c, history, item.readmit(), "TEST-generation");
            return null;
        });
        assertEquals(409, transitions.resume(id, revision, false).status());
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
    }

    @Test void unresolvedDeliveryAndPositivePushEvidenceKeepTheHeadProtected() throws Exception {
        String id = delivered(61);
        firstBatch(id);
        var parked = park(id);
        execute("UPDATE work_delivery_effect SET parked_available=false,parked_fix_id=NULL,state='publishing' WHERE run_id=?", parked.runId());
        int revision = store.history(id).size();
        assertEquals(409, transitions.resume(id, revision, false).status());
        execute("""
                UPDATE work_delivery_effect SET state='refused', parked_fix_id=(
                    SELECT fix_id FROM work_review_fix WHERE work_item_id=work_delivery_effect.work_item_id)
                 WHERE run_id=?
                """, parked.runId());
        execute("UPDATE factory_run SET status='failed',failure_cause='GATE_REFUSED',ended_at=now(),pushed_ref='refs/heads/'||branch WHERE run_id=?", parked.runId());
        assertEquals(200, transitions.resume(id, revision, false).status());
        observer.advance(id);
        assertEquals(1, fixResource.get(id).rounds().size());
        assertFalse(fixResource.get(id).rounds().getFirst().superseded());
=======
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckIT extends WorkReviewRecheckFixture {
    @Inject WorkItemRunBridge bridge;

    /** What a Recheck must keep of a round: all of it but whether it still holds its head. */
    private static String withoutSuperseded(WorkReviewFixResource.Round round) {
        return round.toString().replaceFirst("superseded=(true|false)", "");
    }

    @Test void oneExplicitCommandReadsTheLargerTailAndKeepsBothCharges() throws Exception {
        String id = delivered(61);
        RunResult.RunWorkReady first = mixed(id);
        WorkProgress charged = store.load(id).progress();
        WorkReviewFixResource.Round original = fixResource.get(id).rounds().getFirst();
        assertEquals(2, original.left().getFirst().number());
        assertEquals("review_fix_checks_left", original.reason());
        int revision = store.history(id).size();
        observer.advance(id);
        assertEquals(409, transitions.resume(id, revision - 1, false).status());
        assertEquals(409, transitions.advance(id, revision, transitions.observe(store.load(id)), false, null).status());
        race(id, revision);
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
        observer.advance(id);
        freshObserver().advance(id);
        RunCommand.ExecuteWorkRun retry = dispatchedFix();
        assertNotEquals(first.runId(), retry.runId());
        assertEquals(first.work().generation(), retry.work().generation());
        assertEquals(id, retry.work().workItemId());
        assertEquals(HEAD, batchColumn(id, 2, "reviewed_head"));
        assertNamesTheTest(retry);
        assertNull(fixResource.get(id).logNotice());
        WorkReviewFixResource.Round replaced = fixResource.get(id).rounds().getFirst();
        assertFalse(original.superseded());
        assertTrue(replaced.superseded());
        assertEquals(withoutSuperseded(original), withoutSuperseded(replaced));
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", first.runId()));
        replay(id, first, retry, charged);
    }

    private void race(String id, int revision) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> one = pool.submit(() -> transitions.resume(id, revision, false).status());
            Future<Integer> two = pool.submit(() -> transitions.resume(id, revision, false).status());
            assertEquals(List.of(200, 409), List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS))
                    .stream().sorted().toList());
        }
        assertEquals(409, transitions.resume(id, revision, false).status());
    }

    private void replay(String id, RunResult.RunWorkReady first, RunCommand.ExecuteWorkRun retry, WorkProgress charged)
            throws Exception {
        execute("UPDATE work_run_effect SET ready_processed=false WHERE run_id=?", first.runId());
        bridge.apply(first.runId());
        assertEquals(charged.calls(), store.load(id).progress().calls());
        assertEquals(charged.wallSeconds(), store.load(id).progress().wallSeconds());
        assertEquals(charged.costMillicents(), store.load(id).progress().costMillicents());
        RunResult.RunWorkReady second = new RunResult.RunWorkReady(retry.runId(), retry.work(), SECOND,
                List.of("TEST-file"), Map.of("INPUT", 7L), 8)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1")));
        saga.on(second);
        saga.on(second);
        saga.on(first);
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(2, store.load(id).progress().repairs());
        assertEquals(3, store.load(id).progress().calls());
        assertEquals(charged.wallSeconds() + 8, store.load(id).progress().wallSeconds());
        assertEquals(2, fixResource.get(id).rounds().size());
        assertEquals(1, publications.size());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE run_id=?", first.runId()));
    }

    @Test void aCompletedReviewCanClearTheHeadWithoutReplacingTheHeldBuild() throws Exception {
        String id = delivered(61);
        mixed(id);
        reviewedAt(id, HEAD);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        assertEquals("land", store.load(id).phase());
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
        assertEquals(1, fixResource.get(id).rounds().size());
    }

    @Test void theOldReportAloneCannotStartAnotherRepair() throws Exception {
        String id = delivered(61);
        mixed(id);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        String jobs = "/repos/" + scope + "/actions/jobs/";
        for (int job : List.of(11, 12))
            forge.stubFor(get(urlEqualTo(jobs + job + "/logs")).willReturn(ok("exit code 1")));
        observer.advance(id);
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
        assertEquals("awaiting_input", store.load(id).workflowStatus());
        forge.stubFor(get(urlEqualTo(jobs + "12/logs")).willReturn(ok("WorkGateChannelsIT FAILED")));
        observer.advance(id);
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        assertNamesTheTest(dispatchedFix());
        assertEquals(2, fixResource.get(id).rounds().size());
    }

    /** Everything before the hand-off is older than a /fix that has waited for 31 minutes since. */
    private void handedLongAgo(String id, String heldRun) throws Exception {
        executeWith("UPDATE work_run_effect SET created_at=created_at-interval '2 hours' WHERE work_item_id=? AND run_id<>?", id, heldRun);
        executeWith("UPDATE factory_run SET started_at=started_at-interval '2 hours' WHERE work_item_id=? AND run_id<>?", id, heldRun);
        execute("UPDATE work_review_fix SET created_at=created_at-interval '1 hour' WHERE work_item_id=?", id);
    }

    private void repairedAgain(String id, String manual) throws Exception {
        assertNamesTheTest(dispatchedFix());
        assertEquals(2, fixResource.get(id).rounds().size());
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
        assertEquals(1, count("SELECT count(*) FROM run_cancel WHERE run_id=?", manual));
        assertEquals("failed", runs.find(manual).orElseThrow().status());
    }

    @Test void aFixThatNeverStartedIsWithdrawnAndDoesNotUseUpTheRecheck() throws Exception {
        String id = delivered(61);
        handedLongAgo(id, mixed(id).runId());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        String manual = staleManualFix();
        observer.advance(id);
        repairedAgain(id, manual);
    }

    @Test void aFixThatNeverStartedDoesNotRefuseTheRecheck() throws Exception {
        String id = delivered(61);
        handedLongAgo(id, mixed(id).runId());
        String manual = staleManualFix();
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        stillWaits(manual);
        observer.advance(id);
        repairedAgain(id, manual);
    }

    /** Withdrawn for the first batch and started all the same: it is older than that batch, so only its own state tells. */
    @Test void aFixFromBeforeTheBatchThatStillRunsRefusesTheRecheck() throws Exception {
        String id = delivered(61);
        mixed(id);
        String manual = staleManualFix();
        saga.on(new RunResult.RunStarted(manual, "TEST-unit"));
        assertEquals(409, transitions.resume(id, store.history(id).size(), false).status());
        assertHeld(id);
        runEnded(manual, "cancelled");
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
    }

    /** The start is stored while the batch looks: the old round must stay, or the next sweep finds no Recheck left. */
    @Test void aFixThatStartsMeanwhileKeepsTheRecheck() throws Exception {
        String id = delivered(61);
        handedLongAgo(id, mixed(id).runId());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        String manual = staleManualFix();
        try (var sweep = Executors.newSingleThreadExecutor(); var start = dataSource.getConnection()) {
            start.setAutoCommit(false);
            try (var ps = start.prepareStatement("UPDATE factory_run SET status='running',agent_started_at=now() WHERE run_id=?")) {
                ps.setString(1, manual);
                assertEquals(1, ps.executeUpdate());
            }
            Future<?> swept = sweep.submit(() -> observer.advance(id));
            untilSomebodyWaitsForTheRow();
            start.commit();
            swept.get(30, TimeUnit.SECONDS);
        }
        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING, store.load(id).reason());
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
        assertEquals(0, count("SELECT count(*) FROM run_cancel WHERE run_id=?", manual));
        runEnded(manual, "cancelled");
        observer.advance(id);
        assertNamesTheTest(dispatchedFix());
        assertEquals(2, fixResource.get(id).rounds().size());
    }

    @Test void acknowledgedHoldAlsoProvesTheCheckpoint() throws Exception {
        String id = delivered(61);
        RunResult.RunWorkReady ready = mixed(id);
        saga.on(new RunResult.RunFailed(ready.runId(), "CANCELLED", "TEST held", false, ready.tokenUsage(), List.of()));
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        assertNamesTheTest(dispatchedFix());
    }

    @Test void exhaustedAllowancePreservesTheHandedRound() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        mixed(id);
        int revision = store.history(id).size();
        WorkItemTransitions.Outcome refused = transitions.resume(id, revision, false);
        assertEquals(409, refused.status());
        assertEquals("review_fix_item_limit_reached", refused.reason());
        assertEquals("maxRepairsPerItem", refused.detail());
        assertEquals(revision, store.history(id).size());
        assertHeld(id);
    }

    enum Unsafe { MISSING_HOLD, WRONG_BINDING, WRONG_HEAD, LEFT_MISSING, PENDING, UNCERTAIN, PUSHED, FIXED, MANUAL }

    @ParameterizedTest @EnumSource(Unsafe.class)
    void ambiguousOrPublishedBuildIsNeverReleased(Unsafe state) throws Exception {
        String id = delivered(61);
        String run = mixed(id).runId();
        switch (state) {
            case MISSING_HOLD -> execute("DELETE FROM work_run_hold_outbox WHERE run_id=?", run);
            case WRONG_BINDING -> execute("UPDATE work_run_effect SET preparation_binding=repeat('a',64) WHERE run_id=?", run);
            case WRONG_HEAD -> executeWith("UPDATE factory_run SET checkpoint_head=? WHERE run_id=?", SECOND, run);
            case LEFT_MISSING -> execute("UPDATE work_review_fix SET left_targets=NULL WHERE work_item_id=?", id);
            case PENDING -> execute("""
                    INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state)
                    SELECT attempt_id,work_item_id,generation,run_id,'pending' FROM work_run_effect WHERE run_id=?
                    """, run);
            case UNCERTAIN -> execute("UPDATE factory_run SET status='dispatch_uncertain' WHERE run_id=?", run);
            case PUSHED -> execute("UPDATE factory_run SET status='succeeded',ended_at=now(),pushed_ref='refs/heads/TEST' WHERE run_id=?", run);
            case FIXED -> executeWith("UPDATE work_review_fix SET fixed_head=? WHERE work_item_id=?", FIXED, id);
            case MANUAL -> queueManualFix();
        }
        assertEquals(409, transitions.resume(id, store.history(id).size(), false).status());
        assertHeld(id);
    }

    private void assertHeld(String id) throws Exception {
        observer.advance(id);
        dispatcher.drain();
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
        assertEquals(2, heldCommands.size());
        assertEquals(1, publications.size());
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }
}
