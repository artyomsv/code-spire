package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** A conflict on a head that already had a round: only a round that merged this base commit answers it (artyomsv/code-spire#754). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewNewConflictIT extends WorkReviewRecheckFixture {
    private static final String MOVED_TIP = "6".repeat(40);

    private void recheck(String id) {
        WorkItemTransitions.Outcome outcome = transitions.resume(id, store.history(id).size(), false);
        assertEquals(200, outcome.status(), outcome.reason());
    }

    private static RunResult.RunFailed failure(String runId, String cause) {
        return new RunResult.RunFailed(runId, cause, "TEST-private", false, Map.of("INPUT", 1L), List.of());
    }

    /** The head's check repair failed, and a Recheck found that the head had its repair. @return the run of that repair */
    private String alreadyMade(String id) throws Exception {
        failedChecks(id);
        observer.advance(id);
        String run = dispatchedFix().runId();
        saga.on(failure(run, "AGENT_FAILED"));
        handedAtReview(id, "review_fix_run_failed", HEAD);
        recheck(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_already_made", HEAD);
        return run;
    }

    /** The second round merges {@code tip}, the first one is superseded, and one build was paid for it. */
    private RunCommand.ExecuteWorkRun conflictRepaired(String id, String tip) throws Exception {
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(tip, fix.mergedBaseTip());
        assertEquals(HEAD, fix.execution().baseCommit());
        assertEquals(2, fixResource.get(id).rounds().size());
        assertEquals(tip, batchColumn(id, 2, "base_tip"));
        assertEquals("t", batchColumn(id, 1, "superseded"));
        assertEquals("f", batchColumn(id, 2, "superseded"));
        assertEquals(3, runCount(id));
        return fix;
    }

    /** The item keeps its one round, and no build starts. */
    private void nothingReplaced(String id) throws Exception {
        dispatcher.drain();
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals("f", batchColumn(id, 1, "superseded"));
        assertEquals(2, runCount(id));
    }

    @Test void aConflictAfterChecksWereLeftIsRepairedByRecheck() throws Exception {
        String id = delivered(61);
        mixed(id);
        dirty(HEAD);
        recheck(id);
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = conflictRepaired(id, TIP);
        assertEquals("checks", batchColumn(id, 2, "target_kind"));
        assertNamesTheTest(fix);
        assertTrue(fix.execution().prompt().contains("[blocking conflict]"), fix.execution().prompt());
    }

    @Test void aConflictIsRepairedAlsoFromAlreadyMade() throws Exception {
        String id = delivered(61);
        alreadyMade(id);
        dirty(HEAD);
        recheck(id);
        observer.advance(id);
        conflictRepaired(id, TIP);
    }

    /** Items wait with this false reason since before the rule, and the run worker has ended their held build. */
    @Test void aConflictFalselyCalledTriedIsRepaired() throws Exception {
        String id = delivered(61);
        RunResult.RunWorkReady ready = mixed(id);
        saga.on(failure(ready.runId(), "CANCELLED"));
        WorkItemEvent left = store.load(id);
        append(id, WorkReviewFixLifecycle.handed(left, "review_fix_conflict_already_tried", left.progress().execution()));
        dirty(HEAD);
        recheck(id);
        observer.advance(id);
        conflictRepaired(id, TIP);
    }

    /** A pull request can be pointed back to a base, or the base can be reset. */
    @Test void aBaseThatComesBackWasTriedAlready() throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        conflicts(HEAD);
        observer.advance(id);
        leavesTheConflict(id, dispatchedFix());
        baseIsAt(MOVED_TIP);
        recheck(id);
        observer.advance(id);
        leavesTheConflict(id, conflictRepaired(id, MOVED_TIP));

        baseIsAt(TIP);
        recheck(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_conflict_already_tried", HEAD);
        assertEquals(2, fixResource.get(id).rounds().size());
        assertEquals(3, runCount(id));
    }

    private void leavesTheConflict(String id, RunCommand.ExecuteWorkRun fix) {
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST-reason"))));
        handedAtReview(id, "review_fix_conflict_left", HEAD);
    }

    private void baseIsAt(String tip) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + tip + "\"}}")));
    }

    @Test void anotherBaseCommitIsAnotherConflict() throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        conflicts(HEAD);
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST-reason"))));
        handedAtReview(id, "review_fix_conflict_left", HEAD);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + MOVED_TIP + "\"}}")));
        recheck(id);
        observer.advance(id);
        conflictRepaired(id, MOVED_TIP);
    }

    enum HandedAs { CHECKS_LEFT, ALREADY_MADE }

    @ParameterizedTest @EnumSource(HandedAs.class)
    void twoRechecksOfANewConflictStartOneRound(HandedAs handed) throws Exception {
        String id = delivered(61);
        switch (handed) {
            case CHECKS_LEFT -> mixed(id);
            case ALREADY_MADE -> alreadyMade(id);
        }
        dirty(HEAD);
        int revision = store.history(id).size();
        try (ExecutorService clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> one = clicks.submit(() -> transitions.resume(id, revision, false).status());
            Future<Integer> two = clicks.submit(() -> transitions.resume(id, revision, false).status());
            assertEquals(List.of(200, 409), List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS))
                    .stream().sorted().toList());
        }
        observer.advance(id);
        freshObserver().advance(id);
        conflictRepaired(id, TIP);
        dispatcher.drain();
        assertEquals(3, runCount(id));
    }

    enum MayPush { PUSHED, UNSETTLED_DELIVERY, MANUAL_FIX }

    @ParameterizedTest @EnumSource(MayPush.class)
    void aRoundThatMayHavePushedIsNotReplaced(MayPush state) throws Exception {
        String id = delivered(61);
        String run = alreadyMade(id);
        dirty(HEAD);
        switch (state) {
            case PUSHED -> execute("UPDATE factory_run SET pushed_ref='refs/heads/TEST' WHERE run_id=?", run);
            case UNSETTLED_DELIVERY -> execute("""
                    INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state)
                    SELECT attempt_id,work_item_id,generation,run_id,'pending' FROM work_run_effect WHERE run_id=?
                    """, run);
            case MANUAL_FIX -> saga.on(new RunResult.RunStarted(queueManualFix(), "TEST-unit"));
        }
        recheck(id);
        observer.advance(id);
        // Asserted so that a Recheck that never reached the repair cannot pass here.
        assertEquals(state == MayPush.MANUAL_FIX ? WorkReviewFixes.MANUAL_FIX_RUNNING : "review_fix_already_made", store.load(id).reason());
        nothingReplaced(id);
    }

    @Test void theConflictIsNamedAsTriedOnlyWhenThisBaseWasMerged() throws Exception {
        String id = delivered(61);
        String run = alreadyMade(id);
        dirty(HEAD);
        execute("UPDATE factory_run SET status='dispatch_uncertain',ended_at=NULL WHERE run_id=?", run);
        recheck(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_already_made", HEAD);
        nothingReplaced(id);
        executeWith("UPDATE work_review_fix SET base_branch='main',base_tip=?,repairs_conflict=true WHERE work_item_id=?", TIP, id);
        recheck(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_conflict_already_tried", HEAD);
        nothingReplaced(id);
    }

    @Test void aWaitingConflictIsNotRefusedByRecheck() throws Exception {
        String id = delivered(61);
        mixed(id);
        waitingOnConflict(id);
        conflicts(HEAD);
        recheck(id);
        observer.advance(id);
        conflictRepaired(id, TIP);
        assertEquals("conflict", batchColumn(id, 2, "target_kind"));
    }

    @Test void aConflictThatGoesAwayGivesNoSecondCheckRound() throws Exception {
        String id = delivered(61);
        mixed(id);
        dirty(HEAD);
        recheck(id);
        observer.advance(id);
        saga.on(failure(conflictRepaired(id, TIP).runId(), "AGENT_FAILED"));
        handedAtReview(id, "review_fix_conflict_run_failed", HEAD);
        red(HEAD);
        recheck(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_already_made", HEAD);
        dispatcher.drain();
        assertEquals(2, fixResource.get(id).rounds().size());
        assertEquals(3, runCount(id));
    }

    @Test void aLimitKeepsTheRoundItCouldNotReplace() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        alreadyMade(id);
        dirty(HEAD);
        recheck(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_conflict_limit_reached", HEAD);
        nothingReplaced(id);

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreRepairs(1,
                new WorkLimitRaise.Numbers(3600, 2, 20, 7200, 2_000_000, 40, 16))).statusCode(200);
        red(HEAD);
        observer.advance(id);
        handedAtReview(id, "review_fix_already_made", HEAD);
        nothingReplaced(id);
    }
}
