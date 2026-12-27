package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.factory.FixDispatch;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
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
class WorkReviewCheckRaceIT extends WorkReviewChecksFixture {
    @FunctionalInterface
    private interface Change { void commit() throws Exception; }

    // Freeze only the observers under test. A competing observer can still take the real locks and commit.
    private void afterEvidence(String id, int readers, Change change) throws Exception {
        var arrived = new CountDownLatch(readers);
        var release = new CountDownLatch(1);
        var sweep = freshObserver();
        var provider = ClientProxy.unwrap(checkRepairs).checks;
        sweep.checkRepairs = repairsReading(new WorkReviewChecks() {
            @Override Evidence read(WorkItemEvent item, List<FailedCheck> red, CheckScope scope) {
                Evidence evidence = provider.read(item, red, scope);
                assertEquals(Outcome.READY, evidence.outcome());
                arrived.countDown();
                assertTrue(assertDoesNotThrow(() -> release.await(30, TimeUnit.SECONDS)), "decision barrier timed out");
                return evidence;
            }
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> sweeps = new ArrayList<>();
            for (int i = 0; i < readers; i++) sweeps.add(pool.submit(() -> sweep.advance(id)));
            try {
                assertTrue(arrived.await(30, TimeUnit.SECONDS), "observers did not reach the decision barrier");
                change.commit();
            } finally {
                release.countDown();
            }
            for (var future : sweeps) future.get(30, TimeUnit.SECONDS);
        }
    }

    private void oneRequest(String id, String kind) throws Exception {
        freshObserver().advance(id);
        observer.advance(id);
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals(kind, batchColumn(id, 1, "target_kind"));
        assertEquals(1, WorkItemTransitions.facts(store.history(id)).stream()
                .filter(e -> WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(e.milestone())).count());
        dispatcher.drain();
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(2, runCount(id));
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(1, store.load(id).progress().repairs());
        assertEquals(1, store.load(id).progress().calls());
        assertEquals(1, publications.size());
        forge.verify(0, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
    }

    @Test void simultaneousSweepsCommitOneBatchAndExcludeALaterManualFix() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        afterEvidence(id, 2, () -> assertTrue(fixResource.get(id).rounds().isEmpty()));
        assertTrue(fixDispatch.ownedByFactory(review));
        var repo = sources.get(source).orElseThrow().repository();
        var refused = assertInstanceOf(FixDispatch.Refused.class, fixDispatch.plan(review, "TEST-thread", repo));
        assertTrue(refused.why().contains("the factory is fixing"));
        oneRequest(id, "checks");
    }

    @Test void manualRunQueuedDuringTheReadWinsBeforeTheFactoryClaims() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        afterEvidence(id, 1, () -> {
            queueManualFix();
            assertFalse(fixDispatch.ownedByFactory(review));
        });
        freshObserver().advance(id);
        dispatcher.drain();
        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING, store.load(id).reason());
        assertTrue(fixResource.get(id).rounds().isEmpty());
        assertEquals(1, heldCommands.size());
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(0, store.load(id).progress().repairs());
    }

    enum ChangeDuringRead { POLICY, WAIT_FOR, ATTEMPT, GENERATION, MOVED_HEAD, CLOSED, REVIVING, NEW_REQUEST, NEW_SKIP }

    @ParameterizedTest
    @EnumSource(ChangeDuringRead.class)
    void staleEvidenceCannotCloseThePushedRoundOrStartAnother(ChangeDuringRead change) throws Exception {
        String id = delivered(61);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        failedChecks(id);
        var seen = store.load(id);
        int history = store.history(id).size();
        afterEvidence(id, 1, () -> commit(change, seen));
        nothingStarted(id, change, history);
        if (change == ChangeDuringRead.NEW_SKIP) {
            freshObserver().advance(id);
            assertEquals("ci_failed", batchColumn(id, 1, "state"));
            assertEquals("checks", batchColumn(id, 2, "target_kind"));
        }
    }

    private void commit(ChangeDuringRead change, WorkItemEvent seen) throws Exception {
        String id = seen.workItemId();
        switch (change) {
            case POLICY -> saveCeiling("suggest");
            case WAIT_FOR -> executeWith("UPDATE repository SET checks_scope='ALL' WHERE id=?", repository);
            case ATTEMPT -> startAnotherAttempt(seen);
            case GENERATION -> append(id, seen.readmit());
            case MOVED_HEAD -> executeWith("UPDATE review_status SET commit_sha=? WHERE review_id=?", MOVED, review);
            case CLOSED -> reviews.setPrState(review, "CLOSED");
            case REVIVING -> execute("UPDATE review_checks_wait SET state='reviving' WHERE review_id=?", review);
            case NEW_REQUEST -> {
                // The aggregate has revived the review but its header and wait row still describe the skip.
                int next = events.load(review).size();
                events.append(review, next, List.of(EventEnvelope.domain(review, next, review, null,
                        new DomainEvent.ReviewRequested(FIXED, "TEST-revival"))));
            }
            case NEW_SKIP -> skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        }
    }

    /** Only one attempt per phase may be started, so the observed one ends before the next begins. */
    private void startAnotherAttempt(WorkItemEvent seen) {
        var ended = WorkItemLifecycle.state(seen, "active", seen.reason(), "PHASE_COMPLETED",
                seen.gate(), seen.progress().finish(0, 0, 0));
        append(seen.workItemId(), ended);
        append(seen.workItemId(), WorkItemLifecycle.state(ended, "active", ended.reason(), "PHASE_STARTED",
                ended.gate(), ended.progress().start(UUID.randomUUID(), "review", Instant.now())));
    }

    /** Only the change itself is in the history; the pushed round is as it was, and no run or push followed. */
    private void nothingStarted(String id, ChangeDuringRead change, int history) throws Exception {
        boolean replaced = change == ChangeDuringRead.GENERATION;
        int appended = change == ChangeDuringRead.ATTEMPT ? 2 : replaced ? 1 : 0;
        assertEquals(history + appended, store.history(id).size());
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id));
        assertEquals(replaced ? "ended" : "fixing", batchColumn(id, 1, "state"));
        assertNull(batchColumn(id, 1, "fixed_head"));
        assertNull(batchColumn(id, 1, "still_open"));
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(2, publications.size());
        assertEquals(2, store.load(id).progress().calls());
    }

    @Test void greenRevivalKeepsTheRoundOpenUntilItsClearReview() throws Exception {
        String id = delivered(61);
        var first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        failedChecks(id);
        afterEvidence(id, 1, () -> {
            checks(FIXED, "success");
            execute("UPDATE review_checks_wait SET state='reviving' WHERE review_id=?", review);
        });
        observer.advance(id);
        assertEquals("fixing", batchColumn(id, 1, "state"));
        reviewedAt(id, FIXED);
        observer.advance(id);
        assertEquals("land", store.load(id).phase());
        assertEquals("done", batchColumn(id, 1, "state"));
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals(2, runCount(id));
    }

    @Test void postedBlockerCommitsWhileTheSameHeadSkipIsPaused() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        afterEvidence(id, 1, () -> {
            reviewedAt(id, HEAD, blocker("TEST posted instead"));
            observer.advance(id);
        });
        oneRequest(id, "findings");
        assertTrue(heldCommands.getLast().execution().prompt().contains("TEST posted instead"));
    }

    @Test void aPostedBlockerCannotReuseTheHeadOfAnAttemptedCheckRepair() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        observer.advance(id);
        var repair = dispatchedFix();
        saga.on(new RunResult.RunFailed(repair.runId(), "AGENT_FAILED", "TEST failure", false, Map.of("INPUT", 1L), List.of()));
        handedAtReview(id, "review_fix_run_failed", HEAD);
        reviewedAt(id, HEAD, blocker("TEST posted later"));
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        assertEquals("review_blockers_open", store.load(id).reason());
        dispatcher.drain();
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals(2, heldCommands.size());
        assertEquals(2, store.load(id).progress().calls());
        assertEquals(1, publications.size());
    }

    @Test void aSkipAfterAnAttemptedFindingsBatchKeepsTheOriginalRound() throws Exception {
        String id = handedAfterAFailedRun();
        var original = fixResource.get(id).rounds().getFirst();
        failedChecks(id);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_already_made", HEAD);
        dispatcher.drain();
        assertEquals(List.of(original), fixResource.get(id).rounds());
        assertEquals(2, runCount(id));
        assertEquals(2, heldCommands.size());
        assertEquals(2, store.load(id).progress().calls());
        assertEquals(1, publications.size());
    }

    private RunResult.RunWorkReady rechecking(String id) throws Exception {
        failedChecks(id);
        observer.advance(id);
        var repair = dispatchedFix();
        var ready = new RunResult.RunWorkReady(repair.runId(), repair.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1")));
        saga.on(ready);
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        return ready;
    }

    @Test void concurrentRecheckSweepsAndLateReadinessCanSpendOnlyOneMoreRun() throws Exception {
        String id = delivered(61);
        RunResult.RunWorkReady ready = rechecking(id);
        afterEvidence(id, 2, () -> saga.on(ready));
        observer.advance(id);
        dispatcher.drain();
        dispatcher.drain();
        assertEquals(3, heldCommands.size());
        assertEquals(2, fixResource.get(id).rounds().size());
        assertEquals(2, store.load(id).progress().calls());
        assertEquals(1, publications.size());
    }

    @ParameterizedTest @EnumSource(ChangeDuringRead.class)
    void aChangedReviewOrItemCannotConsumeTheExplicitRetry(ChangeDuringRead change) throws Exception {
        String id = delivered(61);
        rechecking(id);
        WorkItemEvent seen = store.load(id);
        afterEvidence(id, 1, () -> commit(change, seen));
        stillHeld(id);
    }

    @Test void publicationEvidenceIsLockedAgainAfterReadingTheProvider() throws Exception {
        String id = delivered(61);
        RunResult.RunWorkReady ready = rechecking(id);
        afterEvidence(id, 1, () -> transitions.underLock(id, (c, history, item) -> {
            WorkReviewFixRows.lock(c, review);
            try (var ps = c.prepareStatement("UPDATE factory_run SET pushed_ref='refs/heads/TEST' WHERE run_id=?")) {
                ps.setString(1, ready.runId());
                assertEquals(1, ps.executeUpdate());
            }
            return new WorkItemTransitions.Outcome(200, "TEST", item);
        }));
        stillHeld(id);
    }

    private void stillHeld(String id) throws Exception {
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(1, publications.size());
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND NOT superseded", id));
        assertEquals("review_fix_checks_left", batchColumn(id, 1, "reason"));
    }
}
