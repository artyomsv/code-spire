package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A factory pull request that conflicts with its base while its review waits for checks (artyomsv/code-spire#664). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewConflictIT extends WorkReviewChecksFixture {
    private static final String MERGE = "finish the merge of commit `" + TIP + "` into this branch";

    private String conflicting() throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        conflicts(HEAD);
        return id;
    }

    @Test void aConflictStartsOneRepairThatMergesTheBaseAndIsReviewedAgain() throws Exception {
        String id = conflicting();
        observer.advance(id);
        observer.advance(id);
        assertEquals("build", store.load(id).phase(), store.load(id).reason());
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals("conflict", batchColumn(id, 1, "target_kind"));
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(HEAD, fix.execution().baseCommit());
        assertEquals(TIP, fix.mergedBaseTip(), "the base branch as it is now, not the commit the pull request names");
        assertTrue(fix.execution().prompt().contains("T1 [blocking conflict]: " + MERGE), fix.execution().prompt());
        assertFalse(fix.execution().prompt().contains("CI failed"));
        assertTrue(fix.execution().prompt().contains("the build merged the base branch's commit `" + TIP + "`"), fix.execution().prompt());
        assertTrue(fix.execution().prompt().contains("git show '" + HEAD + ":<file>'"), fix.execution().prompt());
        RunCommand.PublishWorkRun permit = pushed(id, fix, built(id, fix, FIXED));
        assertEquals(TIP, permit.permit().mergedBaseTip());
        assertEquals(HEAD, permit.permit().expectedRemoteHead());
        assertEquals("review", store.load(id).phase());
        assertEquals(FIXED, store.load(id).progress().execution().head());
    }

    @Test void aPushThatConflictsAgainIsRepairedOnItsOwnHead() throws Exception {
        String id = conflicting();
        observer.advance(id);
        RunCommand.ExecuteWorkRun first = dispatchedFix();
        pushed(id, first, built(id, first, FIXED));
        waitingOnConflict(id);
        conflicts(FIXED);
        observer.advance(id);
        assertEquals("conflicted", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        assertEquals("fixing", batchColumn(id, 2, "state"));
        assertEquals(FIXED, dispatchedFix().execution().baseCommit());
    }

    @Test void failedChecksAndAConflictAreOneBatch() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        dirty(HEAD);
        observer.advance(id);
        observer.advance(id);
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(TIP, fix.mergedBaseTip());
        String prompt = fix.execution().prompt();
        assertTrue(prompt.contains("T4 [blocking conflict]: " + MERGE), prompt);
        assertTrue(prompt.contains("src/Main.ts:7 error TS9999"));
    }

    /** Without a conflict these logs hand the item over; with one, the merge gives the checks a new run. */
    @Test void failedChecksThatNameNoPlaceDoNotStopTheRepairOfAConflict() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        dirty(HEAD);
        for (int job : List.of(11, 12))
            forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/" + job + "/logs")).willReturn(ok("TEST nothing to see")));
        observer.advance(id);
        assertEquals("conflict", batchColumn(id, 1, "target_kind"));
    }

    @Test void aLimitHandsTheItemOverAndNamesTheConflict() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        RunCommand.ExecuteWorkRun first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        waitingOnConflict(id);
        conflicts(FIXED);
        String manual = staleManualFix();
        observer.advance(id);
        handedAtReview(id, "review_fix_conflict_limit_reached", FIXED);
        stillWaits(manual);
        assertEquals("maxRepairsPerItem", batchColumn(id, 2, "note"));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
    }

    @Test void aFailedRunHandsTheItemOverAndNamesTheConflict() throws Exception {
        String id = conflicting();
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        saga.on(new RunResult.RunFailed(fix.runId(), "AGENT_FAILED", "TEST agent failure", false, Map.of("INPUT", 1L), List.of()));
        handedAtReview(id, "review_fix_conflict_run_failed", HEAD);
        assertEquals("review_fix_conflict_run_failed", batchColumn(id, 1, "reason"));
        recheckStartsAnotherRepair(id, fix);
    }

    /** A findings fix merges no base, so a base the publisher could not read is an ordinary failed run. */
    @Test void aFixThatMergesNoBaseIsNeverToldOfAMissingMerge() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        saga.on(new RunResult.RunFailed(fix.runId(), "BASE_TIP_UNAVAILABLE", "TEST no base", false, Map.of("INPUT", 1L), List.of()));
        handedAtReview(id, "review_fix_run_failed", HEAD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BASE_TIP_UNAVAILABLE", "MERGE_UNRESOLVED"})
    void anUnfinishedMergeIsNamedAndARecheckTriesTheSameHeadAgain(String cause) throws Exception {
        String id = conflicting();
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        saga.on(new RunResult.RunFailed(fix.runId(), cause, "TEST not merged", false, Map.of("INPUT", 1L), List.of()));
        handedAtReview(id, "review_fix_merge_missing", HEAD);
        observer.advance(id);
        handedAtReview(id, "review_fix_merge_missing", HEAD);
        recheckStartsAnotherRepair(id, fix);
    }

    @Test void aRefusedRepairNamesTheProtectedFilesAndARecheckTriesAgain() throws Exception {
        String id = conflicting();
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        saga.on(refused(fix, 12));
        handedAtReview(id, "review_fix_protected_paths", HEAD);
        String note = batchColumn(id, 1, "note");
        assertTrue(note.startsWith("TEST/protected-0.yml, TEST/protected-1.yml") && note.endsWith(" and 2 more"), note);
        recheckStartsAnotherRepair(id, fix);
    }

    /** What the fixer left is shown even though the gate refused the build, beside what refused it. */
    @Test void aRefusedRepairStillShowsWhatTheFixerLeft() throws Exception {
        String id = conflicting();
        observer.advance(id);
        saga.on(refused(dispatchedFix(), 1).withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST reason"))));
        handedAtReview(id, "review_fix_conflict_left", HEAD);
        assertEquals("TEST/protected-0.yml", batchColumn(id, 1, "note"));
        assertEquals("Conflict unresolved", fixResource.get(id).rounds().getFirst().left().getFirst().reason());
    }

    private static RunResult.RunFinished refused(RunCommand.ExecuteWorkRun fix, int files) {
        List<RunResult.BlockedChange> blocked = IntStream.range(0, files)
                .mapToObj(n -> new RunResult.BlockedChange("TEST/protected-" + n + ".yml", "DELETED")).toList();
        return new RunResult.RunFinished(fix.runId(), null, List.of(), blocked, Map.of("INPUT", 1L), false, List.of());
    }

    /** The failed round stays beside the new one: its reason and its run are what the operator decides on. */
    private void recheckStartsAnotherRepair(String id, RunCommand.ExecuteWorkRun first) throws Exception {
        String reason = store.load(id).reason();
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        RunCommand.ExecuteWorkRun again = dispatchedFix();
        assertNotEquals(first.runId(), again.runId());
        List<WorkReviewFixResource.Round> rounds = fixResource.get(id).rounds();
        assertEquals(List.of("handed", "fixing"), rounds.stream().map(WorkReviewFixResource.Round::state).toList());
        assertEquals(List.of(first.runId(), again.runId()), rounds.stream().map(WorkReviewFixResource.Round::runId).toList());
        assertEquals(reason, rounds.getFirst().reason());
        assertEquals(HEAD, again.execution().baseCommit());
        assertEquals(TIP, again.mergedBaseTip());
    }

    @Test void aConflictTheFixerLeavesPublishesNothing() throws Exception {
        String id = conflicting();
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        int pushes = publications.size();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST both sides rewrote it"))));
        handedAtReview(id, "review_fix_conflict_left", HEAD);
        assertEquals(pushes, publications.size());
        assertEquals("Conflict unresolved", fixResource.get(id).rounds().getFirst().left().getFirst().reason());
    }

    @Test void aConflictThatIsGoneWhenReadAgainStartsNothing() throws Exception {
        String id = conflicting();
        gateReads(HEAD);
        observer.advance(id);
        waitsUntouched(id);
    }

    @Test void aReviewThatWaitsWithoutAConflictIsLeftAlone() throws Exception {
        String id = delivered(61);
        waitingForChecks(id);
        conflicts(HEAD);
        observer.advance(id);
        waitsUntouched(id);
        assertEquals("review_in_progress", store.load(id).reason());
    }

    @Test void aLiveManualFixGoesFirst() throws Exception {
        String id = conflicting();
        queueManualFix();
        observer.advance(id);
        waitsUntouched(id);
        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING, store.load(id).reason());
    }

    @Test void approveNamesTheConflictAndRepairsNothing() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        waitingOnConflict(id);
        conflicts(HEAD);
        observer.advance(id);
        waitsUntouched(id);
        assertEquals("review_waits_on_conflict", store.load(id).reason());
        WorkItemResource.View view = resource.get(id);
        assertEquals("review_waits_on_conflict", view.reason());
        assertNull(view.postNextAttemptAt());
    }

    private void waitsUntouched(String id) {
        assertEquals("review", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }
}
