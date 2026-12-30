package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.arc.ClientProxy;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** What starts a conflict's repair, what keeps it from starting, and what it keeps from starting. */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewConflictGuardIT extends WorkReviewChecksFixture {
    @Inject ConflictRepairHold hold;

    private String conflicting() throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        conflicts(HEAD);
        return id;
    }

    /** Land repairs the conflict of a reviewed pull request, so green checks let the review start. */
    @Test void greenChecksLeaveTheConflictToLand() throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        checks(HEAD, "success");
        gateReads(HEAD);
        dirty(HEAD);
        observer.advance(id);
        nothingStarted(id);
    }

    /** The base moved after the skip, and a check it now requires cannot start. */
    @Test void aSkippedReviewWhoseChecksCannotStartAnyMoreIsRepaired() throws Exception {
        String id = delivered(61);
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        conflicts(HEAD);
        observer.advance(id);
        assertEquals("conflict", batchColumn(id, 1, "target_kind"));
        assertEquals("build", store.load(id).phase(), store.load(id).reason());
    }

    @Test void aCheckThatFailedBesideOneThatCannotStartIsRepairedToo() throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        red(HEAD);
        requires("TEST-types", "TEST-never-reported");
        dirty(HEAD);
        observer.advance(id);
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
        String prompt = dispatchedFix().execution().prompt();
        assertTrue(prompt.contains("src/Main.ts:7 error TS9999"), prompt);
        assertTrue(prompt.contains("T2 [blocking conflict]"), prompt);
    }

    /** Without the branch's commit a repair fails, and the head has only one. */
    @Test void anUnknownBaseCommitSpendsNoRepair() throws Exception {
        String id = conflicting();
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main")).willReturn(aResponse().withStatus(404)));
        observer.advance(id);
        nothingStarted(id);
        dirty(HEAD);
        observer.advance(id);
        assertEquals("conflict", batchColumn(id, 1, "target_kind"));
    }

    @Test void aCleanStatusWithoutALiveBaseWaitsWithoutSpendingARepair() throws Exception {
        String id = delivered(61);
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        checks(HEAD, "failure");
        gateReads(HEAD);
        String ref = "/repos/" + scope + "/git/ref/heads/main";
        forge.stubFor(get(urlPathEqualTo(ref)).willReturn(aResponse().withStatus(404)));
        long before = store.load(id).progress().repairs();
        observer.advance(id);
        observer.advance(id);
        nothingStarted(id);
        assertEquals(before, store.load(id).progress().repairs());
        assertEquals(0, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=?", id));
        forge.verify(getRequestedFor(urlPathEqualTo(ref)));
        forge.stubFor(get(urlPathEqualTo(ref)).willReturn(okJson("{\"object\":{\"sha\":\"" + TIP + "\"}}")));
        observer.advance(id);
        observer.advance(id);
        assertEquals(before + 1, store.load(id).progress().repairs());
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals(TIP, dispatchedFix().mergedBaseTip());
    }

    @Test void aConflictThatGoesAwayUnderTheLockStartsNothing() throws Exception {
        String id = conflicting();
        WorkReviewStatusReader original = ClientProxy.unwrap(checkRepairs).statuses;
        WorkReviewCheckRepairs repairs = repairsReading(ClientProxy.unwrap(checkRepairs).checks);
        repairs.statuses = new WorkReviewStatusReader() {
            @Override Observation locked(Connection c, WorkItemEvent item) throws SQLException {
                Observation seen = original.locked(c, item);
                execute("UPDATE review_checks_wait SET conflicting=false WHERE review_id=?", review);
                return seen;
            }
        };
        WorkItemEvent item = store.load(id);
        repairs.repair(new WorkReviewCheckRepairs.Skip(item, original.now(item)));
        nothingStarted(id);
    }

    /** The fixer judged this conflict, so asking it again on the same head is a person's work, not a retry. */
    @Test void aRecheckOfAConflictTheFixerLeftRepairsNothing() throws Exception {
        String id = conflicting();
        observer.advance(id);
        reported(dispatchedFix(), new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST-reason")));
        handedAtReview(id, "review_fix_conflict_left", HEAD);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        String manual = staleManualFix();
        observer.advance(id);
        handedAtReview(id, "review_fix_conflict_already_tried", HEAD);
        stillWaits(manual);
        assertEquals(1, fixResource.get(id).rounds().size());
    }

    /** Whichever target is left, nothing is pushed, so the pull request still conflicts and the reason says so. */
    @ParameterizedTest
    @CsvSource({"LEFT T1: TEST-private-reason, Check unresolved", "LEFT T4: TEST-private-reason, Conflict unresolved"})
    void aMixedRepairThatLeavesATargetNamesTheConflict(String deviation, String shown) throws Exception {
        String id = mixed();
        reported(dispatchedFix(), new StepSummary(List.of(), List.of(), List.of(deviation)));
        handedAtReview(id, "review_fix_conflict_left", HEAD);
        assertEquals(shown, fixResource.get(id).rounds().getFirst().left().getFirst().reason());
    }

    @Test void aMixedRepairWithoutAReportNamesTheConflict() throws Exception {
        String id = mixed();
        reported(dispatchedFix(), null);
        handedAtReview(id, "review_fix_conflict_left", HEAD);
    }

    @Test void onlyTheHeadUnderRepairIsHeld() throws Exception {
        String id = conflicting();
        assertTrue(hold.unlessRepairing(review, HEAD, () -> true));
        observer.advance(id);
        assertFalse(hold.unlessRepairing(review, HEAD, () -> true));
        assertTrue(hold.unlessRepairing(review, FIXED, () -> true), "the head the repair pushes gets its review");
        assertFalse(hold.unlessRepairing(review, FIXED, () -> false), "the claim's own answer");
    }

    /** A start that comes while the repair is being recorded waits for it, and then sees it. */
    @Test void aStartWaitsForARepairThatIsBeingRecorded() throws Exception {
        String id = conflicting();
        WorkItemEvent item = store.load(id);
        CompletableFuture<Boolean> start = QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkReviewFixRows.lock(c, review);
                CompletableFuture<Boolean> waiting = CompletableFuture.supplyAsync(() -> hold.unlessRepairing(review, HEAD, () -> true));
                assertThrows(TimeoutException.class, () -> waiting.get(500, TimeUnit.MILLISECONDS));
                reviewFixes.insert(c, new WorkReviewFixRows.Row(UUID.randomUUID(), item, review, HEAD, "fixing", null, null,
                        List.of(WorkReviewFixPrompt.conflict(1, "main")), false, "conflict", new WorkReviewFixRows.Base("main", TIP, true)));
                return waiting;
            }
        });
        assertFalse(start.get(10, TimeUnit.SECONDS));
    }

    private String mixed() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        dirty(HEAD);
        observer.advance(id);
        return id;
    }

    private void reported(RunCommand.ExecuteWorkRun fix, StepSummary summary) {
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(summary));
    }

    private void nothingStarted(String id) {
        assertEquals("review", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }
}
