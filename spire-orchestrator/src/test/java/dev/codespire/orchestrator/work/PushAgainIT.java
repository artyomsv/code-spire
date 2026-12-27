package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class PushAgainIT extends WorkReviewFixFixture {
    @jakarta.inject.Inject WorkPushAgain pushes;

    @Test @TestSecurity(user="TEST-viewer", roles="spire-viewer")
    void aViewerCannotIssueAPermit() {
        io.restassured.RestAssured.given().contentType("application/json")
                .body(new WorkPushAgain.Opportunity(1, UUID.randomUUID(), UUID.randomUUID(), 1))
                .post("/api/work-items/TEST-item/review-fixes/push-again").then().statusCode(403);
    }

    @Test void aResumedRepairKeepsTheObservedLeaseAcrossParking() throws Exception {
        String id = delivered(61);
        resumeFix(id, MOVED, firstBatch(id));
        var retry = dispatchedFix();
        var attempt = built(id, retry, FIXED);
        delivery.advance(attempt);
        saga.on(new dev.codespire.contract.event.RunPublicationParked(retry.runId(), retry.work(), attempt, FIXED, MOVED, true));
        assertEquals(HEAD, batchColumn(id, 1, "reviewed_head"));
        var offer = fixResource.get(id).pushAgain();
        assertNotNull(offer);
        assertEquals(202, pushes.push(id, offer, "TEST-admin").status());
        delivery.advance(store.load(id).progress().attemptId());
        assertEquals(MOVED, publications.getLast().permit().expectedRemoteHead());
        assertEquals(attempt, publications.getLast().permit().parkedAttemptId());
    }

    @Test void aParkedRepairCanBeDeliveredOnlyOnceWithoutPayingForAnotherBuild() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        var fix = heldCommands.getLast();
        var first = publications.getLast().permit();
        int builds = heldCommands.size(), sent = publications.size();
        saga.on(parked);
        saveCeiling("autonomous");
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        var paid = store.load(id).progress();
        var offer = fixResource.get(id).pushAgain();
        assertNotNull(offer);
        assertEquals(409, fixResource.pushAgain(id, new WorkPushAgain.Opportunity(offer.generation() + 1,
                offer.fixId(), offer.parkedAttemptId(), offer.revision())).getStatus());
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(() -> pushes.push(id, offer, "TEST-one").status());
            var two = pool.submit(() -> pushes.push(id, offer, "TEST-two").status());
            assertEquals(List.of(202, 409), java.util.stream.Stream.of(one.get(), two.get()).sorted().toList());
        }
        assertNull(fixResource.get(id).pushAgain());
        assertTrue(fixResource.get(id).inProgress());
        assertEquals(409, fixResource.pushAgain(id, offer).getStatus());
        saga.on(parked);
        var attempt = store.load(id).progress().attemptId();
        assertNotEquals(offer.parkedAttemptId(), attempt);
        var retry = pushed(id, fix, attempt).permit();
        assertEquals(sent + 1, publications.size());
        assertEquals(offer.parkedAttemptId(), retry.parkedAttemptId());
        assertEquals(first.expectedRemoteHead(), retry.expectedRemoteHead());
        assertEquals(first.mergedBaseTip(), retry.mergedBaseTip());
        assertEquals(first.work(), retry.work());
        assertEquals(first.head(), retry.head());
        assertEquals(attempt, retry.deliveryAttemptId());
        assertTrue(retry.reviewFix());
        var delivered = store.load(id);
        delivery.advance(attempt);
        assertEquals(delivered, store.load(id));
        assertEquals("review", delivered.phase());
        assertEquals(FIXED, delivered.progress().execution().head());
        assertEquals(builds, heldCommands.size());
        assertEquals(paid.runs(), delivered.progress().runs());
        assertEquals(paid.repairs(), delivered.progress().repairs());
        assertEquals(paid.costMillicents(), delivered.progress().costMillicents());
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", parked.runId()));
        reviewedAt(id, FIXED, minor("TEST remaining"));
        observer.advance(id);
        assertEquals("done", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        assertEquals(1, fixResource.get(id).rounds().size());
    }

    @Test void stopWithdrawsPushAgainBeforeTheFirstSweep() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        int sent = publications.size();
        assertEquals(202, fixResource.pushAgain(id, fixResource.get(id).pushAgain()).getStatus());
        var attempt = store.load(id).progress().attemptId();
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND reason='awaiting_send'", attempt));
        assertEquals(200, stop(id).status());
        delivery.advance(attempt);
        assertEquals(sent, publications.size());
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='refused'", attempt));
    }

    @Test void anotherExhaustionOffersOnlyTheNewAttemptAndStopWinsAgainstAStaleClick() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        var first = fixResource.get(id).pushAgain();
        assertEquals(202, fixResource.pushAgain(id, first).getStatus());
        var next = store.load(id).progress().attemptId();
        int before = publications.size();
        delivery.drain();
        assertEquals(before + 1, publications.size());
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND reason='retry_dispatch_pending'", next));
        int sent = publications.size();
        delivery.advance(next);
        assertEquals(sent + 1, publications.size());
        assertEquals(publications.get(sent - 1), publications.getLast());
        saga.on(new dev.codespire.contract.event.RunPublicationClaimed(parked.runId(), next, publications.getLast().permit().issuedAt()));
        delivery.advance(next);
        assertEquals(sent + 1, publications.size());
        saga.on(new dev.codespire.contract.event.RunPublicationParked(parked.runId(), parked.work(), next, FIXED, HEAD, true));
        var second = fixResource.get(id).pushAgain();
        assertEquals(next, second.parkedAttemptId());
        assertEquals(first.fixId(), second.fixId());
        assertEquals(409, fixResource.pushAgain(id, first).getStatus());
        assertEquals(200, stop(id).status());
        assertNull(fixResource.get(id).pushAgain());
        assertEquals(409, fixResource.pushAgain(id, second).getStatus());
    }

    @Test void stopAndPushFromOneRevisionCannotBothWin() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        var offer = fixResource.get(id).pushAgain();
        var stop = new WorkItemControl.LandRequest(id, offer.revision(), "TEST-admin", "TEST-stop");
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var push = pool.submit(() -> pushes.push(id, offer, "TEST-admin").status());
            var stopping = pool.submit(() -> control.stopLand(stop).status());
            int stopped = stopping.get();
            assertTrue(stopped == 200 || stopped == 409);
            assertEquals(stopped == 200 ? 409 : 202, push.get().intValue());
            assertEquals(stopped == 200 ? 1 : 0,
                    count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
            assertEquals(stopped == 200 ? 0 : 1,
                    count("SELECT count(*) FROM work_delivery_effect WHERE run_id=? AND state='publishing'", parked.runId()));
        }
    }

    @Test void aFailureAfterPushKeepsTheDeliveredHead() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        assertEquals(202, fixResource.pushAgain(id, fixResource.get(id).pushAgain()).getStatus());
        var attempt = store.load(id).progress().attemptId();
        delivery.advance(attempt);
        var branch = heldCommands.getLast().execution().branch();
        saga.on(new RunResult.RunFinished(parked.runId(), "refs/heads/" + branch, List.of("TEST-file"),
                List.of(), Map.of("INPUT", 7L), false, List.of()));
        transitions.underLock(id, (c, history, item) -> {
            delivery.stopLocked(c, history, item, delivery.read(c, attempt, true), "policy_changed_before_delivery");
            return null;
        });
        handedAtReview(id, "review_fix_publication_failed", FIXED);
        assertNull(batchColumn(id, 1, "note"));
    }

    @Test void aChangedGateCannotLeaveAnotherOpportunity() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        assertEquals(202, fixResource.pushAgain(id, fixResource.get(id).pushAgain()).getStatus());
        var attempt = store.load(id).progress().attemptId();
        delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(parked.runId(), null, List.of("TEST-file"),
                List.of(new RunResult.BlockedChange("TEST-file", "MODIFY")), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_publication_failed", HEAD);
        assertEquals("GATE_REFUSED", batchColumn(id, 1, "note"));
        assertNull(fixResource.get(id).pushAgain());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
    }

    @Test void lossInFlightAtTheClickPreventsDispatchAndHandsBackTheReviewedExecution() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        int sent = publications.size();
        assertEquals(202, fixResource.pushAgain(id, fixResource.get(id).pushAgain()).getStatus());
        var attempt = store.load(id).progress().attemptId();
        saga.on(new dev.codespire.contract.event.RunPublicationParked(parked.runId(), parked.work(), parked.deliveryAttemptId(), FIXED, HEAD, false));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_publication_failed", HEAD);
        assertEquals(sent, publications.size());
        assertNull(fixResource.get(id).pushAgain());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        assertNotEquals(parked.runId(), dispatchedFix().runId());
    }

    @Test void manualFixAndLostStorageWithdrawTheOpportunity() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        var offer = fixResource.get(id).pushAgain();
        String manual = queueManualFix();
        assertNull(fixResource.get(id).pushAgain());
        assertEquals(409, fixResource.pushAgain(id, offer).getStatus());
        runEnded(manual, "cancelled");
        saga.on(new dev.codespire.contract.event.RunPublicationParked(parked.runId(), parked.work(), parked.deliveryAttemptId(), FIXED, HEAD, false));
        assertNull(fixResource.get(id).pushAgain());
        assertEquals(409, fixResource.pushAgain(id, offer).getStatus());
    }

    private dev.codespire.contract.event.RunPublicationParked exhausted(String id) {
        var fix = firstBatch(id);
        var attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        return new dev.codespire.contract.event.RunPublicationParked(fix.runId(), fix.work(), attempt, FIXED, HEAD, true);
    }

}
