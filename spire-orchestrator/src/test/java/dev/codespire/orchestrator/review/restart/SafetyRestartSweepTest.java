package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.event.RunResult.RunFailed;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ReviewRunBinding.Kind;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.sql.SQLException;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** From the recorded harness call through the failed review, leased restart, next call and posted answer. */
@QuarkusTest
class SafetyRestartSweepTest extends SafetyRestartFixture {
    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"REVIEW", "RECONCILE"})
    void firstDueSweepStartsOneNewPaidRound(Kind kind) throws SQLException {
        RunFailed refusal = refuse(kind, 1);
        ReviewRestart scheduled = row();
        assertEquals(new ReviewRestart.Failure(id, head, 1), scheduled.failure());
        assertEquals(ON.interval(), Duration.between(scheduled.since(), scheduled.dueAt()));
        assertEquals("scheduled", store.viewOf(id, ON.maximum()).orElseThrow().state());
        results.on(refusal);
        sweep.sweep();
        assertEquals(scheduled, row());
        assertTrue(commands.isEmpty());
        assertCharges(kind);

        Duration lastMinute = Duration.ofMinutes(1);
        advance(ON.interval().minus(lastMinute));
        sweep.sweep();
        assertTrue(commands.isEmpty());
        assertEquals(State.SCHEDULED, row().state());
        advance(lastMinute);
        sweep.sweep();
        assertStarted();
        results.on(refusal);
        sweep.sweep();
        assertStarted();
        assertCharges(kind);
        succeed(kind, 2);
        assertCharges(kind, kind);
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"REVIEW", "RECONCILE"})
    void secondRefusalLeavesManualRecoveryAvailable(Kind first) throws SQLException {
        refuse(first, 1);
        advance(ON.interval());
        sweep.sweep();
        assertStarted();
        Kind other = first == Kind.REVIEW ? Kind.RECONCILE : Kind.REVIEW;
        RunFailed second = refuse(other, 2);
        results.on(second);
        assertTrue(store.viewOf(id, ON.maximum()).isEmpty());
        assertEquals(State.STARTED, row().state());
        sweep.sweep();
        assertEquals(1, commands.size());
        assertEquals(ReviewState.Status.FAILED, state().status());
        assertTrue(manual.rerun(ReviewFixtures.WS, ReviewFixtures.REPO, pr));
        assertEquals(2, commands.size());
        assertEquals(3, assertInstanceOf(FetchDiff.class, commands.getLast()).run());
        results.on(second);
        succeed(other, 3);
        assertCharges(first, other, other);
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"REVIEW", "RECONCILE"})
    void aSweepBeforeFailureSettlementPreservesTheRestartForRedelivery(Kind kind) throws SQLException {
        ReviewRestarts.Policy policy = new ReviewRestarts.Policy(Duration.ZERO, FailureOutlook.PROMPT_SAFETY_REFUSED);
        ReviewRestart first = restarts.schedule(id, head, policy).orElseThrow();
        advance(ON.interval());
        sweep.sweep();
        assertTrue(state().isReviewing());
        assertTrue(commands.isEmpty());
        ReviewRestart deferred = row();
        assertEquals(State.SCHEDULED, deferred.state());
        assertEquals(first.failure(), deferred.failure());
        assertEquals(first.number(), deferred.number());
        assertEquals(deferred, restarts.schedule(id, head, policy).orElseThrow());
        RunFailed failure = refuse(kind, 1);
        results.on(failure);
        advance(ON.interval());
        sweep.sweep();
        sweep.sweep();
        assertStarted();
        assertCharges(kind);
    }

    enum LostAfter { CLAIM, ADMISSION }

    @ParameterizedTest
    @EnumSource(LostAfter.class)
    void expiredLeaseResumesOnceEvenIfTheOldClaimantReturns(LostAfter lost) throws SQLException {
        RunFailed refusal = refuse(Kind.REVIEW, 1);
        advance(ON.interval());
        ReviewRestart stale = store.claimDue(20).stream().filter(r -> id.equals(r.reviewId())).findFirst().orElseThrow();
        if (lost == LostAfter.ADMISSION) {
            store.recordStartMode(stale, false);
            assertTrue(lifecycle.request(id, new RestartReview(head, 1)).accepted());
        }
        sweep.sweep();
        assertTrue(commands.isEmpty());
        advance(ReviewRestartStore.CLAIM_LEASE);
        sweep.sweep();
        restart.resume(stale, ON);
        results.on(refusal);
        sweep.sweep();
        assertStarted();
        succeed(Kind.REVIEW, 2);
        assertCharges(Kind.REVIEW, Kind.REVIEW);
    }

    enum Block { CANCEL, OFF, SAME_HEAD, NEW_HEAD, ARCHIVED, CLOSED, NO_ACCOUNT, AUTHOR, OBSERVE }

    @ParameterizedTest
    @EnumSource(Block.class)
    void blockedRestartCannotDispatch(Block block) throws SQLException {
        refuse(Kind.REVIEW, 1);
        apply(block);
        ReviewState before = state();
        advance(ON.interval());
        sweep.sweep();
        sweep.sweep();
        assertEquals(before.round(), state().round());
        assertEquals(before.currentCommit(), state().currentCommit());
        assertTrue(commands.isEmpty());
        assertCharges(Kind.REVIEW);
        assertGateResult(block);
    }

    private void apply(Block block) throws SQLException {
        switch (block) {
            case CANCEL -> assertTrue(restarts.cancel(id));
            case OFF -> enabled = false;
            case SAME_HEAD -> assertTrue(lifecycle.request(id, new RequestReview(head, "rerun", true)).accepted());
            case NEW_HEAD -> assertTrue(lifecycle.request(id, new RequestReview("TEST-next", "UPDATED", false)).accepted());
            case ARCHIVED -> update("UPDATE review_status SET archived_at = now() WHERE review_id = ?");
            case CLOSED -> projection.setPrState(id, "CLOSED");
            case OBSERVE -> observe = true;
            case NO_ACCOUNT -> account = false;
            case AUTHOR -> allowed = false;
        }
    }

    private void assertGateResult(Block block) throws SQLException {
        if (block == Block.NO_ACCOUNT || block == Block.AUTHOR || block == Block.OBSERVE) {
            assertEquals(State.SCHEDULED, row().state());
            assertEquals(1, row().number());
            account = true;
            allowed = true;
            observe = false;
            advance(ON.interval());
            sweep.sweep();
            assertStarted();
        } else {
            assertEquals(State.ENDED, row().state());
        }
    }
}
