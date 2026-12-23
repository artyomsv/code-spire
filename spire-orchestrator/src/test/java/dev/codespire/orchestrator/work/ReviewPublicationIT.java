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
class ReviewPublicationIT extends WorkReviewFixFixture {
    @jakarta.inject.Inject WorkPushAgain pushes;

    @Test @TestSecurity(user="TEST-viewer", roles="spire-viewer")
    void aViewerCannotIssueAPermit() {
        io.restassured.RestAssured.given().contentType("application/json")
                .body(new WorkPushAgain.Opportunity(1, UUID.randomUUID(), UUID.randomUUID(), 1))
                .post("/api/work-items/TEST-item/review-fixes/push-again").then().statusCode(403);
    }

    @Test void aParkedRepairCanBeDeliveredOnlyOnceWithoutPayingForAnotherBuild() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        var fix = heldCommands.getLast();
        var first = publications.getLast().permit();
        int builds = heldCommands.size(), sent = publications.size();
        saga.on(parked);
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
        assertEquals(paid.costMillicents(), delivered.progress().costMillicents());
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", parked.runId()));
        reviewedAt(id, FIXED, minor("TEST remaining"));
        observer.advance(id);
        assertEquals("done", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        assertEquals(1, fixResource.get(id).rounds().size());
    }

    @Test void anotherExhaustionOffersOnlyTheNewAttemptAndStopWinsAgainstAStaleClick() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        var first = fixResource.get(id).pushAgain();
        assertEquals(202, fixResource.pushAgain(id, first).getStatus());
        var next = store.load(id).progress().attemptId();
        delivery.advance(next);
        int sent = publications.size();
        delivery.advance(next);
        assertEquals(sent, publications.size());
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

    @Test void repeatedRefusalSpendsOnlyTheDeliveryAndStopWithdrawsTheBuild() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        int sent = publications.size();
        var paid = store.load(id).progress();
        saga.on(new dev.codespire.contract.event.RunPublicationParked(parked.runId(), parked.work(), parked.deliveryAttemptId(),
                SECOND, HEAD, true));
        assertEquals("deliver", store.load(id).phase());
        saga.on(parked);
        handedAtReview(id, "review_fix_forge_refused", HEAD);
        int events = store.history(id).size();
        saga.on(parked);
        delivery.advance(parked.deliveryAttemptId());
        assertEquals(events, store.history(id).size());
        assertEquals(sent, publications.size());
        var handed = store.load(id).progress();
        assertEquals("completed", handed.attemptState());
        assertEquals(paid.runs(), handed.runs());
        assertEquals(paid.costMillicents(), handed.costMillicents());
        assertEquals(paid.wallSeconds(), handed.wallSeconds());
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", parked.runId()));
        assertEquals(paid.calls(), handed.calls());
        assertEquals("INTERNAL", batchColumn(id, 1, "note"));
        assertEquals("awaiting_delivery", runs.find(parked.runId()).orElseThrow().status());
        assertTrue(reviewFixes.fixingUnderLock(review));
        assertEquals(1, count("""
                SELECT count(*) FROM work_delivery_effect d JOIN work_review_fix f ON f.fix_id=d.parked_fix_id
                WHERE d.attempt_id=? AND d.state='refused' AND d.parked_available AND f.state='handed'
                """, parked.deliveryAttemptId()));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
        assertEquals(200, stop(id).status());
        saga.on(parked);
        stoppedByTheOperator(id);
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE run_id=? AND parked_available", parked.runId()));
    }

    @Test void expirySweepThatReadPublishingBeforeTheHandOffCannotCancelParkedWork() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        var expiry = publications.getLast().permit().expiresAt();
        var target = io.quarkus.arc.ClientProxy.unwrap(delivery);
        var transport = target.transport;
        target.transport = new WorkPublicationTransport() {
            @Override public void cancel(String run) { fail("A stale sweep cancelled parked work"); }
        };
        var original = target.clock;
        var reading = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        target.clock = new WorkClock() {
            @Override public java.time.Instant now() {
                reading.countDown();
                try { assertTrue(resume.await(30, java.util.concurrent.TimeUnit.SECONDS)); }
                catch (InterruptedException failure) { throw new AssertionError(failure); }
                return expiry;
            }
        };
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var sweep = pool.submit(() -> delivery.advance(parked.deliveryAttemptId()));
            try {
                assertTrue(reading.await(30, java.util.concurrent.TimeUnit.SECONDS));
                saga.on(parked);
            } finally { resume.countDown(); }
            sweep.get(30, java.util.concurrent.TimeUnit.SECONDS);
            handedAtReview(id, "review_fix_forge_refused", HEAD);
            assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
        } finally { target.clock = original; target.transport = transport; }
    }

    @Test void lostWorkspaceCannotBeRestoredByAnEarlierMessage() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        saga.on(parked);
        int events = store.history(id).size();
        saga.on(new dev.codespire.contract.event.RunPublicationParked(parked.runId(), parked.work(), parked.deliveryAttemptId(),
                FIXED, HEAD, false));
        saga.on(parked);
        assertEquals(events, store.history(id).size());
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE run_id=? AND parked_available", parked.runId()));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
    }

    @Test void noticeForAnEarlierGenerationCannotHandOverItsSuccessor() throws Exception {
        String id = delivered(61);
        var parked = exhausted(id);
        transitions.underLock(id, (c, history, item) -> {
            store.appendDecision(c, history, item.readmit(), "TEST-next-generation");
            return null;
        });
        var current = store.load(id);
        saga.on(parked);
        assertEquals(current, store.load(id));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", parked.runId()));
        assertEquals(0, count("SELECT count(*) FROM work_delivery_effect WHERE run_id=? AND parked_available", parked.runId()));
    }

    @Test
    void aForgeRefusalHandsOverOnceWithoutRecordingAStop() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        RunResult.RunFailed failed = new RunResult.RunFailed(fix.runId(), "PUSH_REJECTED",
                "refs/heads/TEST-secret", false, Map.of("INPUT", 7L), List.of());
        saga.on(failed);
        delivery.advance(attempt);
        int size = store.history(id).size();
        saga.on(failed);
        delivery.advance(attempt);
        assertEquals(size, store.history(id).size());
        handedAtReview(id, "review_fix_forge_refused", HEAD);
        assertEquals("UNKNOWN", runs.find(fix.runId()).orElseThrow().failureDetail());
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals("review_fix_forge_refused", batchColumn(id, 1, "reason"));
        assertNull(fixResource.get(id).pushAgain());
        assertEquals("UNKNOWN", fixResource.get(id).rounds().getFirst().note());
        List<WorkItemEvent> events = WorkItemTransitions.facts(store.history(id));
        assertFalse(events.toString().contains("TEST-secret"));
        assertFalse(events.stream().anyMatch(event -> "stopped".equals(event.workflowStatus())));
        assertTrue(fixResource.get(id).stoppable());
    }

    @Test
    void refusalWithoutReadinessAlsoKeepsTheSafeCategory() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        saga.on(new RunResult.RunFailed(fix.runId(), "PUSH_REJECTED", "INTERNAL", false, Map.of("INPUT", 7L), List.of()));
        handedAtReview(id, "review_fix_forge_refused", HEAD);
        assertEquals("INTERNAL", batchColumn(id, 1, "note"));
    }

    @Test
    void transportFailureIsNeitherARefusalNorAStop() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFailed(fix.runId(), "PUSH_TRANSPORT_FAILED", "TEST-secret", true, Map.of("INPUT", 7L), List.of()));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_publication_failed", HEAD);
        assertEquals("PUSH_TRANSPORT_FAILED", batchColumn(id, 1, "note"));
    }

    @Test
    void cancelledPublicationStillReleasesTheBuild() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFailed(fix.runId(), "CANCELLED", "TEST-stop", false, Map.of("INPUT", 7L), List.of()));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_stopped", HEAD);
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", fix.runId()));
    }
}
