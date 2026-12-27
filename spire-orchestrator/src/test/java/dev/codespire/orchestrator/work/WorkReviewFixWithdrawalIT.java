package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * When a review fix cancels the {@code /fix} of a person that no worker started: only when the review fix itself starts
 * (artyomsv/code-spire#678). Else both are lost. {@link WorkReviewFixIT} and {@link WorkReviewChecksIT} have the plain case,
 * and the conflict tests the two hand-overs of a conflict.
 */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewFixWithdrawalIT extends WorkReviewChecksFixture {

    private static final Finding BLOCKER = blocker("TEST unresolved blocker");

    private String heldByABlocker() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD, BLOCKER);
        return id;
    }

    /** As the observer asks, for the posted review that it saw. */
    private WorkItemTransitions.Outcome ask(String id, String token) {
        return fixes.request(new WorkReviewFixes.Request(store.load(id), review, BlockingRule.at(BlockApprovalAt.BLOCKER), token));
    }

    @Test
    void anItemAtItsLimitKeepsIt() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        reviewedAt(id, FIXED, BLOCKER);
        String manual = staleManualFix();

        observer.advance(id);

        handedAtReview(id, "review_fix_item_limit_reached", FIXED);
        stillWaits(manual);
    }

    /** The build itself is refused, after every limit allowed it. */
    @Test
    void aBuildThatCannotBeginKeepsIt() throws Exception {
        String id = heldByABlocker();
        String manual = staleManualFix();
        QuarkusMock.installMockForType(new WorkPhaseCapability() {
            @Override
            public boolean available(WorkItemEvent item, String phase) {
                return !"build".equals(phase);
            }
        }, WorkPhaseCapability.class);

        observer.advance(id);

        handedAtReview(id, "review_fix_stopped", HEAD);
        stillWaits(manual);
    }

    @Test
    void aReviewThatChangedKeepsIt() throws Exception {
        String id = heldByABlocker();
        String manual = staleManualFix();
        String token = runToken();
        reviews.markRerunStarted(review, 2);

        assertEquals("review_changed", ask(id, token).reason());

        stillWaits(manual);
    }

    @Test
    void aReviewThatHoldsNothingKeepsIt() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD, minor("TEST lesser finding"));
        String manual = staleManualFix();

        assertEquals("review_unblocked", ask(id, runToken()).reason());

        stillWaits(manual);
    }

    @Test
    void aHeadThatWasFixedOnceKeepsIt() throws Exception {
        String id = handedAfterAFailedRun();
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        String manual = staleManualFix();

        assertEquals("review_fix_already_made", ask(id, runToken()).reason());

        stillWaits(manual);
    }

    @Test
    void checksThatCannotBeReadKeepIt() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        checkRunsAnswer(HEAD, 403);
        String manual = staleManualFix();

        observer.advance(id);

        handedAtReview(id, "review_fix_checks_insufficient", HEAD);
        stillWaits(manual);
    }

    @Test
    void failedChecksThatWereRepairedOnceKeepIt() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        observer.advance(id);
        saga.on(new RunResult.RunFailed(dispatchedFix().runId(), "AGENT_FAILED", "TEST-agent failure", false, Map.of("INPUT", 1L),
                List.of()));
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        String manual = staleManualFix();

        freshObserver().advance(id);

        handedAtReview(id, "review_fix_already_made", HEAD);
        stillWaits(manual);
    }

    /** The checks are the other way to a batch, and it waits for the same cancel. */
    @Test
    void aCheckRepairWaitsWhenTheCancelIsNotSent() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        String manual = staleManualFix();
        controlFails = true;

        observer.advance(id);

        assertEquals("build", store.load(id).phase(), store.load(id).reason());
        assertEquals("failed", runs.find(manual).orElseThrow().status());
        fixIsHeldBack();
        controlFails = false;
        dispatchedFix();
        assertEquals(List.of(manual), withdrawn);
    }

    /** The other builds of the queue would wait with it. */
    @Test
    void theQueueDoesNotWaitForTheSenderOfTheCancel() throws Exception {
        String id = heldByABlocker();
        staleManualFix();
        observer.advance(id);
        isSenderBusy = true;

        fixIsHeldBack();

        assertEquals(1, wakes);
        assertEquals(List.of(), cancels, "the queue asked the broker itself");
    }

    /** One of them given up and the other not would lose the first, with no batch in its place. */
    @Test
    void severalAreGivenUpWithTheBatchAndNoneOfThemIsForgotten() throws Exception {
        String id = heldByABlocker();
        String older = queueManualFix();
        String newer = staleManualFix();
        queuedSince(older, 32);
        controlFails = true;

        observer.advance(id);

        assertEquals("build", store.load(id).phase(), store.load(id).reason());
        for (String manual : List.of(older, newer)) {
            assertEquals("failed", runs.find(manual).orElseThrow().status());
        }
        fixIsHeldBack();
        assertEquals(1, cancels.size(), "each more would wait for the same broker");
        controlFails = false;
        dispatchedFix();
        assertEquals(Set.of(older, newer), Set.copyOf(withdrawn));
    }

    /** No worker was up to read its cancel, and the next one took its command. */
    @Test
    void theBatchWaitsForAWithdrawnFixThatAWorkerStarted() throws Exception {
        String id = heldByABlocker();
        String manual = staleManualFix();
        observer.advance(id);
        saga.on(new RunResult.RunStarted(manual, "TEST-unit"));
        assertEquals(List.of(manual), withdrawn, "the worker that has it now is told");

        fixIsHeldBack();

        runEnded(manual, "cancelled");
        dispatchedFix();
    }

    /** The reviewed head is not the pull request's any more, so the batch would pay for a build that it cannot push. */
    @Test
    void aWithdrawnFixThatPushedHandsTheItemOverBeforeAnythingIsSpent() throws Exception {
        String id = heldByABlocker();
        String manual = staleManualFix();
        observer.advance(id);
        long wall = store.load(id).progress().wallSeconds();
        saga.on(new RunResult.RunStarted(manual, "TEST-unit"));
        runs.apply(new RunResult.RunFinished(manual, "refs/heads/TEST-branch", List.of("TEST-file"), List.of(), null, false,
                List.of()));

        fixIsHeldBack();

        handedAtReview(id, StaleManualFixes.PUSHED, HEAD);
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='refused' AND reason=?", id,
                StaleManualFixes.PUSHED), "it holds no slot and no place in the queue");
        assertEquals(wall, store.load(id).progress().wallSeconds());
    }

    /** Its result was too large for the broker, and the short one that came instead says that it pushed. */
    @Test
    void aWithdrawnFixThatFailedAfterItsPushHandsTheItemOverToo() throws Exception {
        String id = heldByABlocker();
        String manual = staleManualFix();
        observer.advance(id);
        saga.on(new RunResult.RunStarted(manual, "TEST-unit"));
        runs.apply(new RunResult.RunFailed(manual, "RESULT_UNPUBLISHABLE", "TEST too large", false, null, List.of())
                .withFacts(RunFailureFacts.NONE.withPushed(true)));

        fixIsHeldBack();

        handedAtReview(id, StaleManualFixes.PUSHED, HEAD);
    }

    /** The start of one of two is stored while the batch looks at them: then the other keeps its place too. */
    @Test
    void aFixThatStartsMeanwhileKeepsTheOther() throws Exception {
        heldByABlocker();
        String waiting = staleManualFix();
        String starting = staleManualFix();
        try (ExecutorService other = Executors.newSingleThreadExecutor(); Connection start = dataSource.getConnection()) {
            start.setAutoCommit(false);
            try (PreparedStatement ps = start.prepareStatement(
                    "UPDATE factory_run SET status = 'running', agent_started_at = now() WHERE run_id = ?")) {
                ps.setString(1, starting);
                assertEquals(1, ps.executeUpdate());
            }
            Future<Boolean> mayStart = other.submit(this::asksForItsPlace);
            untilSomebodyWaitsForTheRow();
            start.commit();

            assertFalse(mayStart.get(30, TimeUnit.SECONDS));
        }
        stillWaits(waiting);
    }

    /** As the batch asks it, in a transaction that commits. */
    private boolean asksForItsPlace() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            boolean mayStart = !WorkReviewFixRows.manualFixHolds(c, review);
            if (mayStart) {
                StaleManualFixes.withdraw(c, review);
            }
            c.commit();
            return mayStart;
        }
    }

    /** One that still waits its turn holds the batch, so the older one is not given up for nothing. */
    @Test
    void aSecondFixThatIsStillWaitedForKeepsBoth() throws Exception {
        String id = heldByABlocker();
        String manual = staleManualFix();
        queueManualFix();

        observer.advance(id);

        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING, store.load(id).reason());
        stillWaits(manual);
    }
}
