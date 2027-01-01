package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckRaceIT extends WorkReviewRaceFixture {
    @Test void duplicateCommandsAndSweepsSpendOneRepair() throws Exception {
        String id = delivered(61);
        RunResult.RunFailed first = noCheckpoint(id);
        WorkProgress charged = store.load(id).progress();
        WorkReviewFixResource.Round original = fixResource.get(id).rounds().getFirst();
        long effects = effectsFor(id);
        int revision = store.history(id).size();
        duplicatePosts(id, revision);
        assertEquals(revision + 1, store.history(id).size());
        assertEquals(List.of(original), fixResource.get(id).rounds());
        afterEvidence(id, 2, () -> saga.on(first));
        assertEquals(2, fixResource.get(id).rounds().size(), "the concurrent sweeps must start the replacement");
        freshObserver().advance(id);
        RunCommand.ExecuteWorkRun retry = dispatchedFix();
        assertNamesTheTest(retry);
        assertNotEquals(first.runId(), retry.runId());
        assertEquals(HEAD, retry.execution().baseCommit());
        saga.on(first);
        assertUsage(charged, store.load(id).progress());
        replay(retry);
        saga.on(first);
        observer.advance(id);
        dispatcher.drain();
        assertEquals(effects + 1, effectsFor(id));
        assertEquals(3, heldCommands.size());
        assertEquals(1, publications.size());
        assertRounds(id, original);
        assertCharge(charged, store.load(id).progress());
    }

    private static void assertCharge(WorkProgress charged, WorkProgress after) {
        assertEquals(charged.repairs() + 1, after.repairs());
        assertEquals(charged.runs(), after.runs());
        assertEquals(charged.calls() + 1, after.calls());
        assertEquals(charged.wallSeconds() + 8, after.wallSeconds());
    }

    private void duplicatePosts(String id, int revision) throws Exception {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> one = pool.submit(() -> resumeReview(id, revision).extract().statusCode());
            Future<Integer> two = pool.submit(() -> resumeReview(id, revision).extract().statusCode());
            assertEquals(List.of(200, 409), List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS))
                    .stream().sorted().toList());
        }
        resumeReview(id, revision).statusCode(409);
    }

    private static void assertUsage(WorkProgress charged, WorkProgress current) {
        assertEquals(charged.calls(), current.calls());
        assertEquals(charged.wallSeconds(), current.wallSeconds());
        assertEquals(charged.costMillicents(), current.costMillicents());
    }

    private void replay(RunCommand.ExecuteWorkRun retry) {
        RunResult.RunWorkReady second = new RunResult.RunWorkReady(retry.runId(), retry.work(), SECOND,
                List.of("TEST-file"), Map.of("INPUT", 7L), 8)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1")));
        saga.on(second);
        saga.on(second);
    }

    private void assertRounds(String id, WorkReviewFixResource.Round original) {
        List<WorkReviewFixResource.Round> rounds = fixResource.get(id).rounds();
        assertEquals(2, rounds.size());
        WorkReviewFixResource.Round prior = rounds.getFirst();
        assertTrue(prior.superseded());
        assertEquals(original.id(), prior.id());
        assertEquals(original.runIds(), prior.runIds());
        assertEquals("review_fix_checks_left", prior.reason());
        assertFalse(prior.left().isEmpty());
        assertEquals(original.left(), prior.left());
        assertFalse(rounds.getLast().superseded());
        assertEquals("review_fix_checks_left", rounds.getLast().reason());
    }

    enum Guard { ROUND, TOKEN, AUTHORITY, PREPARATION, MANUAL, LIMIT, HEAD, CLOSED }

    @ParameterizedTest @EnumSource(Guard.class)
    void aChangedGuardKeepsTheOriginalRound(Guard guard) throws Exception {
        String id = delivered(61);
        noCheckpoint(id);
        resumeReview(id).statusCode(200);
        Before before = before(id);
        afterEvidence(id, 1, () -> change(id, guard));
        if (guard == Guard.LIMIT) before = new Before(before.rounds(), before.attempts(), before.effects(), WorkProgress.REPAIRS_PER_ITEM);
        unchanged(id, before);
        freshObserver().advance(id);
        unchanged(id, before);
    }

    private void change(String id, Guard guard) throws Exception {
        switch (guard) {
            case ROUND -> skipped(id, ChecksWaitStatus.CHECKS_FAILED);
            case TOKEN -> execute("UPDATE review_status SET run_token='TEST-other' WHERE review_id=?", review);
            case AUTHORITY -> execute("DELETE FROM work_source_actor WHERE source_id=?", source);
            case PREPARATION -> append(id, store.load(id).prepared(preparation("TEST-other-admin")));
            case MANUAL -> queueManualFix();
            case LIMIT -> repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM);
            case HEAD -> executeWith("UPDATE review_status SET commit_sha=? WHERE review_id=?", SECOND, review);
            case CLOSED -> reviews.setPrState(review, "CLOSED");
        }
    }

    @Test void anUnavailableBuildLeavesTheReviewAbleToTryAgain() throws Exception {
        String id = delivered(61);
        noCheckpoint(id);
        resumeReview(id).statusCode(200);
        Before before = before(id);
        publicationSupported = false;
        observer.advance(id);
        unchanged(id, before);
        publicationSupported = true;
        freshObserver().advance(id);
        assertNamesTheTest(dispatchedFix());
        assertEquals(2, fixResource.get(id).rounds().size());
    }

    @Test void lossOfCapabilityAfterTheStartCheckRollsBackTheReplacement() throws Exception {
        String id = delivered(61);
        noCheckpoint(id);
        resumeReview(id).statusCode(200);
        Before before = before(id);
        int revision = store.history(id).size();
        AtomicInteger reads = new AtomicInteger();
        QuarkusMock.installMockForType(new WorkPhaseCapability() {
            @Override public boolean available(WorkItemEvent item, String phase) {
                return !"build".equals(phase) || reads.incrementAndGet() == 1;
            }
        }, WorkPhaseCapability.class);
        assertThrows(RuntimeException.class, () -> observer.advance(id));
        assertEquals(2, reads.get());
        assertEquals(revision, store.history(id).size());
        unchanged(id, before);
    }

    private record Before(List<WorkReviewFixResource.Round> rounds, long attempts, long effects, long repairs) {}

    private long effectsFor(String id) throws SQLException {
        return count("SELECT count(*) FROM work_run_effect WHERE work_item_id=?", id);
    }

    private Before before(String id) throws SQLException {
        return new Before(fixResource.get(id).rounds(),
                count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", id),
                effectsFor(id), store.load(id).progress().repairs());
    }

    private void unchanged(String id, Before before) throws SQLException {
        dispatcher.drain();
        assertEquals(before, before(id));
        assertEquals(2, heldCommands.size());
        assertEquals(1, publications.size());
    }
}
