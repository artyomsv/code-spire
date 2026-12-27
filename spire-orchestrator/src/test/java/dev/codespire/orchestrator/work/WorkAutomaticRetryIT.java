package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What lets an item that waits at review go on by itself, and how often (artyomsv/code-spire#754). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkAutomaticRetryIT extends WorkAutomaticRetryFixture {
    @Test void aNewConflictStartsOneRepairWithoutAPerson() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        watch.check();
        assertEquals(List.of("AUTOMATIC_RETRY", "PHASE_STARTED", "REVIEW_FIX_REQUESTED", "PHASE_STARTED"), lastMilestones(id, 4));
        assertEquals("retry_new_conflict", marks(id).getFirst().reason());
        repairOf(id, TIP);
        assertEquals("t", batchColumn(id, 1, "superseded"));
        assertEquals(List.of(true, false), fixResource.get(id).rounds().stream().map(WorkReviewFixResource.Round::superseded).toList());
        theWatchStartsNothing(id);
        assertEquals(3, runCount(id));
    }

    @Test void aConflictBesideAPostedReviewIsRepaired() throws Exception {
        String id = handedAfterAFailedRun();
        conflictsNow(TIP);
        watch.check();
        repairOf(id, TIP);
    }

    @Test void aFindingTheFixerCalledWrongIsNotAnsweredByAMerge() throws Exception {
        String id = delivered(61);
        leftTheFirstTarget(firstBatch(id));
        handedAtReview(id, "review_fix_findings_left", HEAD);
        conflictsNow(TIP);
        theWatchStartsNothing(id);
    }

    /** A transport failure leaves delivery uncertain even when the watch sees a new conflict. */
    @Test void aFailedPushNeedsAnOperatorEvenWithoutACancellation() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        saga.on(failure(fix.runId(), "PUSH_TRANSPORT_FAILED"));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_publication_failed", HEAD);
        assertEquals("PUSH_TRANSPORT_FAILED", batchColumn(id, 1, "note"));
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='refused'", attempt));
        conflictsNow(TIP);

        executeWith("INSERT INTO run_cancel(run_id,reason) VALUES (?,'TEST-reason')", fix.runId());
        theWatchStartsNothing(id);
        executeWith("DELETE FROM run_cancel WHERE run_id=?", fix.runId());
        theWatchStartsNothing(id);
        assertTrue(marks(id).isEmpty());
    }

    @Test void aRecheckedStopIsRepairedOnce() throws Exception {
        String id = delivered(61);
        saga.on(failure(firstBatch(id).runId(), "CANCELLED"));
        handedAtReview(id, "review_fix_run_failed", HEAD);
        conflictsNow(TIP);
        theWatchStartsNothing(id);

        recheck(id);
        observer.advance(id);
        assertEquals("review_blockers_open", store.load(id).reason());
        watch.check();
        repairOf(id, TIP);
    }

    @Test void theSameFactsStartNothing() throws Exception {
        String id = conflictLeft();
        conflictsNow(TIP);
        int tickets = ticketReads();
        theWatchStartsNothing(id);
        assertEquals(tickets, ticketReads());
        assertEquals(0, fileReads());
    }

    @Test void aBaseMoveThatTouchesNothingStartsNothing() throws Exception {
        String id = conflictLeft();
        conflictsNow(MOVED_TIP);
        baseMoved(TIP, MOVED_TIP, "TEST-base-only-file");
        int tickets = ticketReads();
        theWatchStartsNothing(id);
        assertEquals(3, fileReads(), "the lists are read once in two passes");
        assertEquals(tickets, ticketReads());

        conflictsNow(LATER_TIP);
        baseMoved(TIP, LATER_TIP, SHARED_FILE);
        watch.check();
        repairOf(id, LATER_TIP);
    }

    /** Else the limit takes the item from the review it still waits for, over a move that is no reason to build. */
    @Test void aBaseMoveThatTouchesNothingNamesNoLimit() throws Exception {
        String id = conflictLeft();
        costUsedUp(id);
        conflictsNow(MOVED_TIP);
        baseMoved(TIP, MOVED_TIP, "TEST-base-only-file");
        theWatchStartsNothing(id);
        assertEquals("review_fix_conflict_left", store.load(id).reason());

        conflictsNow(LATER_TIP);
        baseMoved(TIP, LATER_TIP, SHARED_FILE);
        watch.check();
        handedAtReview(id, "review_fix_conflict_limit_reached", HEAD);
    }

    @Test void aBaseThatKeepsMovingGivesOneTry() throws Exception {
        String id = conflictLeft();
        conflictsNow(MOVED_TIP);
        baseMoved(TIP, MOVED_TIP, SHARED_FILE);
        watch.check();
        saga.on(failure(repairOf(id, MOVED_TIP).runId(), "AGENT_FAILED"));
        handedAtReview(id, "review_fix_conflict_run_failed", HEAD);

        conflictsNow(LATER_TIP);
        baseMoved(TIP, LATER_TIP, SHARED_FILE);
        baseMoved(MOVED_TIP, LATER_TIP, SHARED_FILE);
        theWatchStartsNothing(id);
        assertEquals(1, marks(id).size());
    }

    @Test void aRecheckDoesNotRenewTheTry() throws Exception {
        String id = handedAfterAFailedRun();
        conflictsNow(TIP);
        watch.check();
        saga.on(failure(repairOf(id, TIP).runId(), "AGENT_FAILED"));
        recheck(id);
        observer.advance(id);
        assertEquals("review_blockers_open", store.load(id).reason());

        conflictsNow(MOVED_TIP);
        baseMoved(TIP, MOVED_TIP, SHARED_FILE);
        theWatchStartsNothing(id);
        assertEquals(1, marks(id).size());
    }

    @Test void aPassedReviewOpensTheLandGateWithoutABuild() throws Exception {
        String id = checksLeft();
        reviewedAt(id, HEAD);
        openAt(HEAD, "clean", "success");
        long runs = runCount(id);
        watch.check();
        asksForLand(id);
        assertEquals(List.of("AUTOMATIC_RETRY", "PHASE_STARTED", "PHASE_COMPLETED", "GATE_OPENED"), lastMilestones(id, 4));
        assertEquals("retry_review_passed", marks(id).getFirst().reason());
        assertEquals(review, store.load(id).progress().execution().reviewId());
        assertEquals(runs, runCount(id));
        theWatchStartsNothing(id);
        approve(id);
    }

    enum Reviewed { BLOCKED, CLEAR_BESIDE_A_CONFLICT }

    @ParameterizedTest @EnumSource(Reviewed.class)
    void aBlockingReviewOrAConflictOpensNoGate(Reviewed reviewed) throws Exception {
        String id = conflictLeft();
        switch (reviewed) {
            case BLOCKED -> {
                reviewedAt(id, HEAD, blocker("TEST unresolved blocker"));
                openAt(HEAD, "clean", "success");
            }
            case CLEAR_BESIDE_A_CONFLICT -> {
                reviewedAt(id, HEAD);
                conflictsNow(TIP);
            }
        }
        theWatchStartsNothing(id);
    }

    @ParameterizedTest @ValueSource(strings = {"maxRepairsPerItem", "maxCostMillicents"})
    void aUsedUpLimitIsNamedOnce(String limit) throws Exception {
        String id = "maxRepairsPerItem".equals(limit) ? checksLeftWithNoRepair() : checksLeft();
        if ("maxCostMillicents".equals(limit)) costUsedUp(id);
        conflictsNow(TIP);
        int tickets = ticketReads();
        watch.check();
        handedAtReview(id, "review_fix_conflict_limit_reached", HEAD);
        assertEquals(limit, resource.get(id).limitStop().limit(), "Raise limits is offered");
        theWatchStartsNothing(id);
        assertEquals(List.of(), marks(id));
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals(tickets, ticketReads());
    }
}
