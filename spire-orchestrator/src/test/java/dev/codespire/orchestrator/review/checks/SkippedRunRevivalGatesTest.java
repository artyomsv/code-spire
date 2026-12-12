package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.event.DomainEvent.ReviewCancelled;
import dev.codespire.contract.lifecycle.ReviewLifecycle;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.repository.StartReview;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a green read never revives: a review that moved on, one an operator stopped, and one an automatic review of the
 * pull request would not start now. A refused revival leaves the run skipped, so a later read tries again.
 */
class SkippedRunRevivalGatesTest extends SkippedRunFixture {

    /**
     * A dashboard Re-run lands while the revival reads the forge: the revival re-checks the aggregate under the round
     * lock, finds the round moved, and admits nothing, so the head is not reviewed twice.
     */
    @Test
    void aReRunDuringTheReadIsNeverFollowedByASecondRound() {
        ChecksWait skip = skipped();
        verdict = green();
        duringRead = () -> requestRun(HEAD);
        resolver().reconsider(skip);
        assertEquals(2, runRequests().size(), "round 1 and the dashboard's Re-run only");
        assertTrue(clearedClaims.isEmpty());
    }

    /**
     * Under "Immediately" a push is admitted with no lock; one that lands after the revival's round was accepted and
     * before its start is sent takes the review. The start is sent only while the revived round is current, so the push's
     * head is the only one fetched.
     */
    @Test
    void aPushAdmittedBeforeTheImmediateSendIsNeverSentTheRevivedStart() {
        skipped();
        setting = StartReview.IMMEDIATELY;
        verdict = green();
        duringHeader = () -> requestRun(NEXT_HEAD);
        wake(HEAD);
        assertEquals(List.of(NEXT_HEAD), fetches().stream().map(fetch -> fetch.commit()).toList());
        assertEquals(ChecksWait.Stage.REVIVED, stage(), "the revival is over either way");
    }

    @Test
    void aNewCommitAfterTheSkipLeavesNothingToRevive() {
        ChecksWait skip = skipped();
        requestRun(NEXT_HEAD);
        verdict = green();
        int readsBefore = reads.size();
        resolver().reconsider(skip);
        wake(HEAD);
        assertEquals(List.of(HEAD, NEXT_HEAD), runRequests().stream().map(r -> r.commit()).toList());
        assertEquals(readsBefore, reads.size(), "no forge read for a head the review moved past");
    }

    /** An operator's Stop while the checks read red: the run is not this skip's, and no green read restarts it. */
    @Test
    void aStoppedReviewIsNeverRevived() {
        requestRun(HEAD);
        verdict = red("TEST-java-kotlin");
        duringRead = () -> state = new ReviewLifecycle().evolve(state, new ReviewCancelled("TEST-stopped"));
        wake(HEAD);
        assertNull(waits.rowOf(REVIEW_ID), "the stopped run's skip is not recorded as a skip");
        verdict = green();
        wake(HEAD);
        sweep().sweep();
        assertTrue(revivals().isEmpty());
        assertEquals(ReviewState.Status.CANCELLED, state.status());
    }

    /** The switch for skipped reviews is off: neither a webhook nor the sweep reads or revives the skipped head. */
    @Test
    void switchedOffASkippedReviewIsNotReadOrRevived() {
        skipped();
        verdict = green();
        int readsBefore = reads.size();
        for (Optional<AutomaticRestart> values : List.of(Optional.<AutomaticRestart>empty(),
                Optional.of(new AutomaticRestart(false, true, 15, 24, 3)))) {
            restartValues = values;
            wake(HEAD);
            sweep().sweep();
        }
        assertEquals(readsBefore, reads.size());
        assertTrue(revivals().isEmpty());
        assertEquals(ChecksWait.Stage.SKIPPED, stage());

        restartValues = Optional.of(AutomaticRestart.DEFAULT);
        wake(HEAD);
        assertEquals(1, revivals().size(), "switched on again, the same skip is revived");
    }

    /** A close after a skip appends nothing to the cancelled aggregate; the review row's state refuses the revival. */
    @Test
    void aClosedPullRequestIsNotRevived() {
        skipped();
        prState = "MERGED";
        verdict = green();
        wake(HEAD);
        assertTrue(revivals().isEmpty());
        assertEquals(ChecksWait.Stage.SKIPPED, stage(), "refused, the run stays skipped");
    }

    @Test
    void anArchivedReviewIsNotReadOrRevived() {
        skipped();
        archived = true;
        int readsBefore = reads.size();
        verdict = green();
        wake(HEAD);
        assertEquals(readsBefore, reads.size(), "no forge read for an archived review");
        assertTrue(revivals().isEmpty());
    }

    /** Archived between the read and the revival: the check under the round lock refuses it. */
    @Test
    void aReviewArchivedDuringTheReadIsNotRevived() {
        ChecksWait skip = skipped();
        verdict = green();
        duringRead = () -> archived = true;
        resolver().reconsider(skip);
        assertTrue(revivals().isEmpty());
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
    }

    @Test
    void observeModeRevivesNothing() {
        skipped();
        observeOnly = true;
        verdict = green();
        wake(HEAD);
        assertTrue(revivals().isEmpty());
        assertTrue(clearedClaims.isEmpty());
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
    }

    /** The author left the reviewer's allowlist since the skip: no automatic review starts for them. */
    @Test
    void anAuthorNoLongerAllowedIsNotRevived() {
        skipped();
        authorAdmitted = false;
        verdict = green();
        wake(HEAD);
        assertTrue(revivals().isEmpty());
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
    }

    /**
     * Round 1's skip was revived, and round 2 on the same head was skipped too. A late reader holding round 1's skipped
     * row revives nothing: round 2's own row is the one a green read revives.
     */
    @Test
    void aStaleSkipOfAnEarlierRoundRevivesNothing() {
        ChecksWait first = skipped();
        verdict = green();
        wake(HEAD);
        verdict = red("TEST-java-kotlin");
        wake(HEAD);
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
        verdict = green();
        resolver().reconsider(first);
        assertEquals(1, revivals().size(), "round 1's revival only");
    }

    /** No usable reviewer account: nothing is admitted, and the skip stays for a later read once one is selected. */
    @Test
    void aReviewWithNoReviewerAccountIsNotRevived() {
        skipped();
        hasReviewerAccount = false;
        verdict = green();
        wake(HEAD);
        assertTrue(revivals().isEmpty());
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
    }
}
