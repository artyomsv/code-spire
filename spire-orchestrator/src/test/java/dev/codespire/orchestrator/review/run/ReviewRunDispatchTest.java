package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.port.ScmType;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.KeyAddressChangedException;
import dev.codespire.orchestrator.factory.SeatsRestingException;
import dev.codespire.orchestrator.provider.ProviderRole;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether a funded review call becomes one queued row and one command on the review lane, and a refusal costs nothing.
 * A plain unit test: every collaborator is faked, and a fake method this path must not reach throws.
 */
class ReviewRunDispatchTest extends ReviewRunDispatchFixture {

    /** A request's scaled wall clock reaches the run command; none takes the configured base (6c). */
    @Test
    void theRequestsWallClockReachesTheCommand() {
        ReviewRunRequest scaled = new ReviewRunRequest(REQUEST.repositoryId(), REQUEST.binding(), REQUEST.choice(),
                REQUEST.prompt(), REQUEST.inputs(), 1500);

        dispatch().dispatch(scaled);

        RunCommand.ExecuteReviewRun command = assertInstanceOf(RunCommand.ExecuteReviewRun.class, reviewLane.getFirst());
        assertEquals(1500, command.execution().maxWallClockSeconds());
        assertEquals(1500L, rows.getFirst().wallClockSeconds(), "the admitted row keeps the run's allowance");
        assertEquals(SECRET_VERSION, rows.getFirst().credentialVersion(), "the row names the secret the run was given");
        assertEquals(new dev.codespire.contract.work.HarnessPayer(MEMBER.toString(), SECRET_VERSION),
                command.execution().payer(), "and the command says the same, for the worker to return");
    }

    @Test
    void aFundedReviewRunIsQueuedAndSentOnTheReviewLane() {
        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        String runId = ReviewRunIds.of(REPO, ScmType.GITHUB, CALL);
        assertEquals(new ReviewRunDispatch.Dispatched(runId), outcome);
        assertEquals(1, rows.size());
        assertEquals("REVIEW", rows.getFirst().kind());
        assertEquals(CALL.reviewId(), rows.getFirst().reviewId());
        assertEquals(HEAD, rows.getFirst().baseCommit(), "the row's base commit is the head the review reads");
        assertTrue(buildLane.isEmpty(), "a review never rides the build lane");
        RunCommand.ExecuteReviewRun command = assertInstanceOf(RunCommand.ExecuteReviewRun.class, reviewLane.getFirst());
        assertEquals(CALL, command.review());
        assertEquals(HEAD, command.execution().baseCommit());
        assertEquals("TEST-source", command.execution().branch());
        assertEquals(600, command.execution().maxWallClockSeconds());
        assertEquals(600L, rows.getFirst().wallClockSeconds(), "the admitted row keeps the run's allowance");
        assertEquals("TEST-packed-scm:" + runId + ":TEST-reviewer", command.execution().scmCredential(),
                "the clone credential is the reviewer account's");
        assertEquals(List.of(ProviderRole.REVIEWER), accountsAsked, "the factory account is never used");
    }

    @Test
    void aSpentPoolIsRefusedWithItsReason() {
        fundingRefusal = "subscription_unavailable";

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.Refused("subscription_unavailable"), outcome);
        assertTrue(rows.isEmpty(), "a refusal writes no row");
        assertTrue(reviewLane.isEmpty() && buildLane.isEmpty(), "and sends nothing");
    }

    /** The note and attention row name the cap that fired, its figure and the field to raise (2026-12-02). */
    @Test
    void aCapRefusalNamesItsAxisAndFigure() {
        fundingCap = CapRefusal.callCapReached(41, 40);

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.Refused("deployment_call_cap_reached: call cap reached — 41 calls in the"
                + " current window; raise the Call cap (calls per window) in Settings -> General"), outcome);
        assertTrue(rows.isEmpty(), "a refusal writes no row");
    }

    /** Every seat rests: the note carries the time the first returns, and no row is written (2026-12-03). */
    @Test
    void restingSeatsRefuseTheDispatchWithTheSentence() {
        java.time.Instant back = java.time.Instant.parse("2026-12-03T10:00:00Z");
        fundingResting = back;

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.Refused(
                new SeatsRestingException("codex", back).runRefusal()), outcome);
        assertTrue(rows.isEmpty(), "a refusal writes no row");
        assertTrue(reviewLane.isEmpty() && buildLane.isEmpty(), "and sends nothing");
    }

    @Test
    void aSpentKeyBudgetRefusesTheDispatchWithTheDate() {
        fundingBudgetResets = java.time.Instant.parse("2027-01-01T00:00:00Z");

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.Refused("No TEST-vendor key can be used now, and at least one has reached"
                + " its budget. The first budget starts again on 2027-01-01 00:00 UTC. Raise a budget to continue."), outcome);
        assertTrue(rows.isEmpty(), "a refusal writes no row");
        assertTrue(reviewLane.isEmpty() && buildLane.isEmpty(), "and sends nothing");
    }

    @Test
    void aKeyThatWaitsForACheckRefusesTheDispatchWithWhatToPress() {
        fundingKeyWaits = true;

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.Refused(new KeyAddressChangedException("TEST-vendor").runRefusal()), outcome);
        assertTrue(rows.isEmpty(), "a refusal writes no row");
        assertTrue(reviewLane.isEmpty() && buildLane.isEmpty(), "and sends nothing");
    }

    /** The id is deterministic, so a redelivered dispatch matches the row the first one wrote and sends nothing. */
    @Test
    void aCallAlreadyQueuedIsNotSentAgain() {
        rowAccepted = false;

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.AlreadyQueued(ReviewRunIds.of(REPO, ScmType.GITHUB, CALL)), outcome);
        assertTrue(reviewLane.isEmpty());
    }

    @Test
    void anUnacknowledgedLaunchIsUncertain() {
        launchOutcome = new RunLaunch.Uncertain(new IllegalStateException("TEST-no-ack"));

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.Uncertain(ReviewRunIds.of(REPO, ScmType.GITHUB, CALL)), outcome);
    }

    /**
     * Step 5: the review's execution protects the pull request's target branch, which the run worker's init then
     * keeps under refs/spire-base for the agent to diff against.
     */
    @Test
    void theDispatchProtectsTheReviewsTargetBranch() {
        dispatch().dispatch(REQUEST);

        RunCommand.ExecuteReviewRun command = assertInstanceOf(RunCommand.ExecuteReviewRun.class, reviewLane.getFirst());
        assertEquals("TEST-main", command.execution().protectedBranch());
        assertFalse(command.execution().pushesToAnExistingBranch(), "a review still pushes nothing");
    }

    /** With no target branch the agent has nothing to diff against, so nothing is funded or sent. */
    @Test
    void aReviewWithNoTargetBranchIsRefused() {
        destBranch = "";

        ReviewRunDispatch.Outcome outcome = dispatch().dispatch(REQUEST);

        assertEquals(new ReviewRunDispatch.Refused("review_run_target_unavailable"), outcome);
        assertTrue(rows.isEmpty(), "a refusal writes no row");
        assertTrue(reviewLane.isEmpty(), "and sends nothing");
    }
}
