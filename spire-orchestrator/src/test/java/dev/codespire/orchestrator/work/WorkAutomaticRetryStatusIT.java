package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkAutomaticRetryStatusIT extends WorkAutomaticRetryFixture {
    @Inject WorkAutomaticRetryStart decisions;
    @Inject WorkLandReads landReads;
    @Inject WorkClock clock;

    private String waiting() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD);
        observer.advance(id);
        asksForLand(id);
        assertEquals(List.of("status"), resource.get(id).automaticRetry().waitsFor());
        return id;
    }

    enum Merge { CLEAN, CONFLICT }

    private void failing(Merge merge) {
        gateReads(HEAD);
        checks(HEAD, "failure");
        if (merge == Merge.CONFLICT) dirty(HEAD);
        else forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + TIP + "\"}}")));
    }

    @ParameterizedTest @EnumSource(Merge.class)
    void watchWithdrawsTheGateAndStartsOnePinnedBatch(Merge merge) throws Exception {
        String id = waiting();
        WorkGate gate = store.load(id).gate();
        failing(merge);
        watch.check();
        watch.check();
        assertEquals("build", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals(1, repairMarks(id));
        assertEquals("retry_land_status", marks(id).getFirst().reason());
        assertEquals(1, store.load(id).progress().repairs());
        assertBatch(id, merge);
        assertWithdrawn(id, gate);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(HEAD, fix.execution().baseCommit());
        assertEquals(TIP, fix.mergedBaseTip());
        assertTrue(fix.execution().prompt().contains("TEST-ci said so"));
    }

    private UUID publishRepair(String id) throws Exception {
        var original = store.load(id);
        failing(Merge.CLEAN);
        watch.check();
        var fix = dispatchedFix();
        assertEquals(original.control().branch(), fix.execution().branch());
        assertTrue(fix.execution().pushesToAnExistingBranch());
        assertEquals(HEAD, fix.execution().baseCommit());
        UUID attempt = built(id, fix, FIXED);
        var permit = pushed(id, fix, attempt).permit();
        assertTrue(permit.reviewFix());
        assertEquals(HEAD, permit.expectedRemoteHead());
        assertEquals(TIP, permit.mergedBaseTip());
        assertEquals(FIXED, permit.head());
        var pushed = store.load(id).progress().execution();
        assertEquals(original.progress().execution().pullRequest(), pushed.pullRequest());
        assertEquals(FIXED, pushed.head());
        assertNull(pushed.reviewId());
        assertEquals(1, pullRequestsOpened());
        return attempt;
    }

    private void replayPublication(String id, UUID attempt) {
        var item = store.load(id);
        saga.on(new RunResult.RunFinished(item.progress().execution().runId(), "refs/heads/" + item.control().branch(),
                List.of("TEST-file"), List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
        assertEquals(item, store.load(id));
        assertEquals(2, publications.size());
    }

    @Test void onlyGreenChecksAndANewClearReviewOpenAnotherGate() throws Exception {
        String id = waiting();
        var old = store.load(id).gate();
        var completed = events.load(review).getLast();
        UUID attempt = publishRepair(id);
        replayPublication(id, attempt);
        gateReads(FIXED);
        checks(FIXED, "success");
        domain.on(completed);
        observer.advance(id);
        assertEquals("review", store.load(id).phase());
        assertNull(store.load(id).gate());
        assertEquals("fixing", batchColumn(id, 1, "state"));
        assertWithdrawn(id, old);

        waitingForChecks(id);
        checks(FIXED, "pending");
        domain.on(completed);
        observer.advance(id);
        assertEquals("review", store.load(id).phase());
        assertNull(store.load(id).gate());

        // A review can finish before CI, or a late status can turn red after the reviewer started.
        reviewedAt(id, FIXED);
        for (String state : List.of("pending", "failure")) {
            checks(FIXED, state);
            freshObserver().advance(id);
            assertEquals("review_waiting_for_checks", store.load(id).reason());
            assertNull(store.load(id).gate());
            assertEquals("fixing", batchColumn(id, 1, "state"));
            assertNull(batchColumn(id, 1, "fixed_head"));
        }
        gateReads(MOVED);
        checks(MOVED, "success");
        observer.advance(id);
        assertNull(store.load(id).gate());
        gateReads(FIXED);
        checks(FIXED, "success");
        reviewedAt(id, FIXED);
        freshObserver().advance(id);
        var item = store.load(id);
        assertEquals("land", item.phase(), item.reason());
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals("OPEN", item.gate().state());
        assertEquals(FIXED, item.gate().artifact());
        assertNotEquals(old.id(), item.gate().id());
        assertEquals("done", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        assertEquals(1, item.progress().repairs());
        replayPublication(id, attempt);
        observer.advance(id);
        assertWithdrawn(id, old);
        assertEquals(item, store.load(id));
    }

    enum ReviewOutcome { FAILED_CHECKS, BLOCKED }

    @ParameterizedTest @EnumSource(ReviewOutcome.class)
    void aFailedRepairedHeadReturnsToTheNormalRepairLoop(ReviewOutcome outcome) throws Exception {
        String id = waiting();
        var old = store.load(id).gate();
        publishRepair(id);
        if (outcome == ReviewOutcome.FAILED_CHECKS) {
            failedChecks(id);
        } else {
            gateReads(FIXED);
            checks(FIXED, "success");
            reviewedAt(id, FIXED, blocker("TEST new blocker"));
        }
        observer.advance(id);
        assertEquals("build", store.load(id).phase());
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        assertEquals(outcome == ReviewOutcome.BLOCKED ? "done" : "ci_failed", batchColumn(id, 1, "state"));
        assertEquals(outcome == ReviewOutcome.BLOCKED ? "findings" : "checks", batchColumn(id, 2, "target_kind"));
        assertEquals(FIXED, batchColumn(id, 2, "reviewed_head"));
        assertWithdrawn(id, old);
    }

    private void assertBatch(String id, Merge merge) throws Exception {
        boolean conflict = merge == Merge.CONFLICT;
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
        assertEquals(conflict ? "2" : "1", batchColumn(id, 1, "target_count"));
        assertEquals(conflict ? "t" : "f", batchColumn(id, 1, "repairs_conflict"));
        assertEquals("main", batchColumn(id, 1, "base_branch"));
        assertEquals(TIP, batchColumn(id, 1, "base_tip"));
        assertFalse(batchColumn(id, 1, "encode(targets,'escape')").contains("TEST-ci said so"));
        assertFalse(store.history(id).toString().contains("TEST-ci said so"));
    }

    private void assertWithdrawn(String id, WorkGate gate) throws Exception {
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED'", gate.id()));
        assertEquals(409, transitions.answer(gate.id(), gate.version(), "TEST-late", true, null, "TEST-admin").status());
        assertEquals(0, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='land'", id));
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, merges());
        assertEquals(0, fileReads());
    }

    @Test void missingPinLeavesTheGateOpenUntilTheNextGoodRead() throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main")).willReturn(notFound()));
        theWatchStartsNothing(id);
        asksForLand(id);
        assertEquals(0, store.load(id).progress().repairs());
        failing(Merge.CLEAN);
        watch.check();
        assertEquals(1, repairMarks(id));
    }

    enum ForgeChange { CLEARED, MOVED_HEAD }

    @ParameterizedTest @EnumSource(ForgeChange.class)
    void changedEvidenceLeavesTheGateOpen(ForgeChange change) throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        QuarkusMock.installMockForType(new WorkReviewFixModel() {
            @Override boolean sameModel(WorkItemEvent item) {
                if (change == ForgeChange.MOVED_HEAD) openAt(MOVED, "blocked", "failure");
                else checks(HEAD, "success");
                return false;
            }
        }, WorkReviewFixModel.class);
        int reads = pullReads();
        theWatchStartsNothing(id);
        assertTrue(pullReads() >= reads + 3);
        asksForLand(id);
        noRepair(id, 0);
    }

    @Test void anotherAutomaticFixOwnsThePullRequest() throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        try (Connection c = dataSource.getConnection()) {
            reviewFixes.insert(c, new WorkReviewFixRows.Row(UUID.randomUUID(), store.load(id), review, MOVED, "fixing", null, null,
                    List.of(WorkReviewFixPrompt.conflict(1, "main")), false, "conflict", new WorkReviewFixRows.Base("main", TIP, true)));
        }
        theWatchStartsNothing(id);
        assertTrue(resource.get(id).automaticRetry().busy());
        asksForLand(id);
    }

    @Test void aPolicyChangeCannotSpendTheOpenGatesRepair() throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        LimitRaiseCalls.MappedLabel label = new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-land");
        WorkPolicyLimits limits = new WorkPolicyLimits(3600, 4, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**"));
        label.limitedTo(limits, Map.entry(WorkPolicy.Phase.REVIEW, "approve"));
        theWatchStartsNothing(id);
        assertEquals(0, store.load(id).progress().repairs());
    }

    /** Stop after the final read, before the real decision locks. A timeout must fail even if the watch catches an exception. */
    private static final class Barrier {
        final AtomicInteger declined = new AtomicInteger();
        final CountDownLatch arrived;
        final CountDownLatch release = new CountDownLatch(1);

        Barrier(int readers) { arrived = new CountDownLatch(readers); }

        void pause() {
            arrived.countDown();
            assertTrue(assertDoesNotThrow(() -> release.await(30, TimeUnit.SECONDS)), "decision was never released");
        }
    }

    private Barrier pauseWatches(int readers) {
        Barrier barrier = new Barrier(readers);
        var real = ClientProxy.unwrap(decisions);
        QuarkusMock.installMockForType(new WorkAutomaticRetryStart() {
            @Override WorkItemTransitions.Outcome start(Try attempt) {
                barrier.pause();
                var result = real.start(attempt);
                if (result == null) barrier.declined.incrementAndGet();
                return result;
            }
        }, WorkAutomaticRetryStart.class);
        return barrier;
    }

    private void oneRepair(String id, WorkGate gate) throws Exception {
        var history = WorkItemTransitions.facts(store.history(id));
        var item = store.load(id);
        assertEquals(history.getLast(), item);
        assertEquals("build", item.phase());
        assertEquals("active", item.workflowStatus());
        assertEquals(1, item.progress().repairs());
        assertEquals(1, repairMarks(id));
        var mark = WorkAutomaticRetry.used(history, HEAD, WorkAutomaticRetry.Kind.REPAIR).orElseThrow();
        assertEquals("retry_land_status", mark.reason());
        assertEquals(gate.generation(), mark.generation());
        assertEquals(gate.id(), mark.gate().id());
        assertEquals("SUPERSEDED", mark.gate().state());
        assertFalse(mark.progress().reserved());
        assertEquals(1, history.stream().filter(e -> WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(e.milestone())).count());
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id));
        assertEquals(HEAD, batchColumn(id, 1, "reviewed_head"));
        assertEquals(Long.toString(gate.generation()), batchColumn(id, 1, "generation"));
        assertBatch(id, Merge.CLEAN);
        assertWithdrawn(id, gate);
        assertEquals(HEAD, dispatchedFix().execution().baseCommit());
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(2, runCount(id));
        assertEquals(1, publications.size());
    }

    @Test void simultaneousDecisionsAndRedeliverySpendOneRepair() throws Exception {
        String id = waiting();
        WorkGate gate = store.load(id).gate();
        failing(Merge.CLEAN);
        Barrier barrier = pauseWatches(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(watch::check);
            var second = pool.submit(watch::check);
            try {
                assertTrue(barrier.arrived.await(30, TimeUnit.SECONDS));
                asksForLand(id);
            } finally {
                barrier.release.countDown();
            }
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
        }
        assertEquals(1, barrier.declined.get());
        var committed = store.history(id);
        watch.check();
        assertEquals(committed, store.history(id));
        oneRepair(id, gate);
    }

    @Test void restartAndANewGateOnTheSameHeadDoNotRenewTheRepair() throws Exception {
        String id = waiting();
        WorkGate original = store.load(id).gate();
        failing(Merge.CLEAN);
        watch.check();
        var fix = dispatchedFix();
        saga.on(failure(fix.runId(), "AGENT_FAILED"));
        handedAtReview(id, "review_fix_run_failed", HEAD);
        recheck(id);
        observer.advance(id);
        asksForLand(id);
        var replacement = store.load(id).gate();
        assertNotEquals(original.id(), replacement.id());
        assertEquals(original.generation(), replacement.generation());

        // The watch can consider this gate again. Only durable evidence of the previous attempt survives.
        var fresh = new WorkAutomaticRetryMemory();
        fresh.clock = clock;
        QuarkusMock.installMockForType(fresh, WorkAutomaticRetryMemory.class);
        failing(Merge.CLEAN);
        int reads = pullReads();
        theWatchStartsNothing(id);
        assertTrue(pullReads() >= reads + 2);
        assertEquals(replacement, store.load(id).gate());
        assertEquals(1, repairMarks(id));
        assertEquals(1, store.load(id).progress().repairs());
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id));
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
    }

    enum Winner { APPROVAL, REPLACEMENT, MANUAL_FIX, HEAD, GENERATION }

    @ParameterizedTest @EnumSource(Winner.class)
    void staleWatchLeavesTheWinningDecisionIntact(Winner winner) throws Exception {
        String id = waiting();
        var seen = store.load(id);
        failing(Merge.CLEAN);
        Barrier barrier = pauseWatches(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var sweep = pool.submit(watch::check);
            List<EventEnvelope> committed;
            try {
                assertTrue(barrier.arrived.await(30, TimeUnit.SECONDS));
                switch (winner) {
                    case APPROVAL -> approve(id);
                    case REPLACEMENT -> {
                        WorkGate replacement = continueLand(id, HEAD).gate();
                        assertNotEquals(seen.gate().id(), replacement.id());
                        assertEquals("OPEN", replacement.state());
                        assertEquals(HEAD, replacement.artifact());
                    }
                    case MANUAL_FIX -> queueManualFix();
                    case HEAD -> assertEquals(MOVED, continueLand(id, MOVED).progress().execution().head());
                    case GENERATION -> append(id, seen.readmit());
                }
                committed = store.history(id);
            } finally {
                barrier.release.countDown();
            }
            sweep.get(30, TimeUnit.SECONDS);
            assertEquals(1, barrier.declined.get());
            assertEquals(committed, store.history(id));
            assertEquals(committed.getLast().payload(), store.load(id));
        }
        if (winner == Winner.APPROVAL) {
            assertEquals("APPROVED", store.load(id).gate().state());
            assertEquals(seen.gate().id(), store.load(id).gate().id());
            assertEquals(HEAD, latestEffect(id, "approved_head"));
        }
        if (winner == Winner.MANUAL_FIX) assertEquals(seen.gate(), store.load(id).gate());
        if (winner == Winner.GENERATION) assertEquals(seen.generation() + 1, store.load(id).generation());
        noRepair(id, winner == Winner.APPROVAL ? 1 : 0);
    }

    private void noRepair(String id, int lands) throws Exception {
        assertEquals(0, repairMarks(id));
        assertEquals(0, store.load(id).progress().repairs());
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id));
        assertEquals(lands, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='land'", id));
        assertEquals(lands, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        dispatcher.drain();
        assertEquals(1, heldCommands.size());
        assertEquals(1, runCount(id));
        assertEquals(0, merges());
    }

    @Test void repairWinsAgainstAnApprovalThatAlreadyReadTheOpenGate() throws Exception {
        String id = waiting();
        WorkGate gate = store.load(id).gate();
        failing(Merge.CLEAN);
        Barrier barrier = new Barrier(1);
        var real = ClientProxy.unwrap(landReads);
        QuarkusMock.installMockForType(new WorkLandReads() {
            @Override String answerFailure(WorkItemEvent item, WorkSourceRegistry.Source source) {
                String failure = real.answerFailure(item, source);
                assertNull(failure);
                barrier.pause();
                return null;
            }
            @Override LandState readPullRequest(WorkItemEvent item, long number) {
                return real.readPullRequest(item, number);
            }
        }, WorkLandReads.class);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var answer = pool.submit(() -> transitions.answer(gate.id(), gate.version(), "TEST-racing", true, null, "TEST-admin"));
            try {
                assertTrue(barrier.arrived.await(30, TimeUnit.SECONDS));
                watch.check();
                assertEquals(1, repairMarks(id));
            } finally {
                barrier.release.countDown();
            }
            assertEquals(409, answer.get(30, TimeUnit.SECONDS).status());
        }
        oneRepair(id, gate);
    }

    @Test void rollbackRestoresTheGateAndAllowanceAndTheNextWatchCanRetry() throws Exception {
        String id = waiting();
        WorkGate gate = store.load(id).gate();
        var before = store.history(id);
        long attempts = count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", id);
        long effects = count("SELECT count(*) FROM work_item_outbox WHERE work_item_id=?", id);
        failing(Merge.CLEAN);
        var real = ClientProxy.unwrap(fixes);
        var injected = new AtomicBoolean();
        QuarkusMock.installMockForType(new WorkReviewFixes() {
            @Override WorkItemTransitions.Outcome checks(Connection c, List<EventEnvelope> history, WorkReviewCheckRepair repair)
                    throws SQLException, IOException {
                var outcome = real.checks(c, history, repair);
                assertEquals(1, repairMarks(id));
                assertEquals(1, outcome.item().progress().repairs());
                if (injected.compareAndSet(false, true)) throw new SQLException("TEST-failure before commit");
                return outcome;
            }
            @Override Optional<WorkLandFixes.Fix> current(Connection c, List<EventEnvelope> history) throws SQLException {
                return real.current(c, history);
            }
        }, WorkReviewFixes.class);
        watch.check();
        assertTrue(injected.get());
        assertEquals(before, store.history(id));
        assertEquals(attempts, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", id));
        assertEquals(effects, count("SELECT count(*) FROM work_item_outbox WHERE work_item_id=?", id));
        assertTrue(store.load(id).progress().reserved());
        assertEquals(gate, store.load(id).gate());
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='OPEN' AND version=?", gate.id(), gate.version()));
        noRepair(id, 0);
        watch.check();
        watch.check();
        oneRepair(id, gate);
    }

    enum Guard { APPROVED, REJECTED, EXPIRED, MANUAL_REVIEW, AUTHORITY, LIMIT, BUSY, DRAFT, EXCLUDED, CONFLICT_ONLY, BLOCKED }

    @ParameterizedTest @EnumSource(Guard.class)
    void noRepairWhenTheDecisionIsIneligible(Guard guard) throws Exception {
        String id = guard == Guard.MANUAL_REVIEW ? atLandGate("autonomous-land-review-approve") : waiting();
        WorkGate gate = store.load(id).gate();
        failing(Merge.CLEAN);
        switch (guard) {
            case APPROVED -> approve(id);
            case REJECTED -> assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-stop", false, null, "TEST-admin").status());
            case EXPIRED -> clockAt(gate.expiresAt().plusSeconds(1));
            case MANUAL_REVIEW -> { }
            case AUTHORITY -> execute("DELETE FROM work_source_actor WHERE source_id=?", source);
            case LIMIT -> repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM);
            case BUSY -> queueManualFix();
            case DRAFT -> {
                ObjectNode draft = (ObjectNode) mapper.readTree(pullJson("open", false, HEAD, "blocked", null));
                forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(draft.put("draft", true).toString())));
            }
            case EXCLUDED -> requires("TEST-other");
            case CONFLICT_ONLY -> conflictsNow(TIP);
            case BLOCKED -> reviewedAt(id, HEAD, blocker("TEST-blocker"));
        }
        theWatchStartsNothing(id);
        assertEquals(0, repairMarks(id));
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id));
    }
}
