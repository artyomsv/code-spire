package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkStatusPublicationIT extends WorkStatusRetryFixture {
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

    @Test void replayAndDelayedReviewCannotOpenAGate() throws Exception {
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
    }

    @Test void pendingChecksAndAMovedHeadCannotOpenAGate() throws Exception {
        String id = waiting();
        publishRepair(id);
        gateReads(FIXED);
        checks(FIXED, "pending");
        reviewedAt(id, FIXED);
        freshObserver().advance(id);
        assertEquals("review_waiting_for_checks", store.load(id).reason());
        assertNull(store.load(id).gate());
        assertEquals("fixing", batchColumn(id, 1, "state"));
        assertNull(batchColumn(id, 1, "fixed_head"));
        gateReads(MOVED);
        checks(MOVED, "success");
        observer.advance(id);
        assertNull(store.load(id).gate());
    }

    @Test void aConflictAfterAClearReviewStartsRepairWithoutWaitingForMissingChecks() throws Exception {
        String id = waiting();
        publishRepair(id);
        conflicts(FIXED);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + MOVED_TIP + "\"}}")));
        reviewedAt(id, FIXED);
        freshObserver().advance(id);
        var item = store.load(id);
        assertEquals("build", item.phase(), item.reason());
        assertEquals(2, item.progress().repairs());
        assertEquals(FIXED, batchColumn(id, 2, "reviewed_head"));
        assertEquals("conflict", batchColumn(id, 2, "target_kind"));
        assertEquals(MOVED_TIP, batchColumn(id, 2, "base_tip"));
    }

    @Test void sweepDelegatesTheReadAfterAClearReview() throws Exception {
        String id = waiting();
        publishRepair(id);
        gateReads(FIXED);
        checks(FIXED, "pending");
        reviewedAt(id, FIXED);
        WorkReview sweep = freshObserver();
        List<Runnable> reads = new java.util.ArrayList<>();
        sweep.checkQueue = new WorkReviewCheckQueue() {
            @Override boolean offer(WorkReviewCheckRepairs.Skip skip, Runnable read) {
                return reads.add(read);
            }
        };
        int before = pullReads();
        sweep.enqueue(id);
        assertEquals(before, pullReads());
        assertEquals(1, reads.size());
        reads.getFirst().run();
        assertEquals("review_waiting_for_checks", store.load(id).reason());
    }

    @Test void aLastingBaseRefRefusalHandsOverTheRepairedHead() throws Exception {
        String id = waiting();
        publishRepair(id);
        gateReads(FIXED);
        checks(FIXED, "failure");
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(aResponse().withStatus(403)));
        reviewedAt(id, FIXED);
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_insufficient", FIXED);
        assertEquals(1, store.load(id).progress().repairs());
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
    }

    @Test void aLateFailureAfterAClearReviewStartsACountedRepair() throws Exception {
        String id = waiting();
        publishRepair(id);
        gateReads(FIXED);
        checks(FIXED, "failure");
        reviewedAt(id, FIXED);
        freshObserver().advance(id);
        assertEquals("build", store.load(id).phase(), store.load(id).reason());
        assertEquals(2, store.load(id).progress().repairs());
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 2, "reviewed_head"));
        assertEquals("checks", batchColumn(id, 2, "target_kind"));
        assertEquals(TIP, batchColumn(id, 2, "base_tip"));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @org.junit.jupiter.params.provider.ValueSource(strings = "success")
    void passingOrAbsentChecksAllowAFreshGateAfterReview(String state) throws Exception {
        String id = waiting();
        var old = store.load(id).gate();
        UUID attempt = publishRepair(id);
        gateReads(FIXED);
        checks(FIXED, state);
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
}
