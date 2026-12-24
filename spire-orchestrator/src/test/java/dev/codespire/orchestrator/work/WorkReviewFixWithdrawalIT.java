package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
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
        String id = delivered(61, "autonomous-two-runs");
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

        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING, store.load(id).reason());
        assertTrue(fixResource.get(id).rounds().isEmpty());
        assertEquals("queued", runs.find(manual).orElseThrow().status());
        controlFails = false;
        freshObserver().advance(id);
        assertEquals("build", store.load(id).phase(), store.load(id).reason());
        assertEquals("failed", runs.find(manual).orElseThrow().status());
    }

    /** Each try can wait for the broker, under the locks of the item and the review. */
    @Test
    void theFirstCancelThatIsNotSentIsTheLastTry() throws Exception {
        String id = heldByABlocker();
        String older = queueManualFix();
        String newer = staleManualFix();
        queuedSince(older, 32);
        controlFails = true;

        observer.advance(id);

        assertEquals(List.of(older), cancels);
        assertEquals("queued", runs.find(newer).orElseThrow().status());
        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING, store.load(id).reason());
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
