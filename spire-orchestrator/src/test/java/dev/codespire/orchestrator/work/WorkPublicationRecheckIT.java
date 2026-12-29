package dev.codespire.orchestrator.work;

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
class WorkPublicationRecheckIT extends WorkReviewChecksFixture {
    @Inject WorkPushAgain pushes;

    @Test void aFindingsGateRefusalAlsoFreesTheHeadOnRecheck() throws Exception {
        String id = delivered(61);
        var fix = firstBatch(id);
        saga.on(new RunResult.RunFinished(fix.runId(), null, List.of("TEST-file"),
                List.of(new RunResult.BlockedChange("TEST-file", "MODIFY")), Map.of("INPUT", 7L), false, List.of()));
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_protected_paths", HEAD);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        assertHistory(id, "findings");
    }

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
        assertEquals(1, before.progress().runs());
        assertEquals(2, before.progress().repairs());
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
        saveCeiling("autonomous");
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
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
        assertEquals(paid.runs(), active.progress().runs());
        assertEquals(paid.repairs() + 1, active.progress().repairs());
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
        String id = delivered(61);
        repairsUsed(id, dev.codespire.contract.work.WorkProgress.REPAIRS_PER_ITEM - 1);
        firstBatch(id);
        park(id);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        handedAtReview(id, "review_fix_item_limit_reached", HEAD);
        assertEquals("maxRepairsPerItem", batchColumn(id, 2, "note"));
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
    }
}
