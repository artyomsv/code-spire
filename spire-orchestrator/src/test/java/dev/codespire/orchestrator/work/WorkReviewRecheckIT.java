package dev.codespire.orchestrator.work;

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

    @Test void externalFailuresOnRecheckLeaveTheUnpublishedBuildHeld() throws Exception {
        String id = delivered(61);
        var first = mixed(id);
        var original = fixResource.get(id).rounds();
        for (int job : List.of(11, 12))
            forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/" + job + "/logs"))
                    .willReturn(ok("Connection timeout fetching a plugin")));
        for (int i = 0; i < 2; i++) {
            assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
            observer.advance(id);
            handedAtReview(id, "review_fix_checks_external", HEAD);
            dispatcher.drain();
            assertEquals(original, fixResource.get(id).rounds());
            assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", first.runId()));
            assertEquals(2, heldCommands.size());
            assertEquals(1, publications.size());
        }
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
        forge.verify(2, getRequestedFor(urlEqualTo("/repos/" + scope + "/actions/jobs/12/logs")));
        assertNull(fixResource.get(id).logNotice());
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
    }
}
