package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.repository.StartReview;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A skipped head whose checks pass on a CI re-run is reviewed again with no person in the loop (spired.dev, PR 530:
 * a CodeQL job failed on a network fault, passed on its re-run, and the review stayed "Skipped: checks failed").
 * The webhook of the re-run's suite, or the sweep when that webhook is lost, reads the skipped head; green admits a new
 * round through the aggregate, which waits for its own checks and starts on their green read.
 */
class SkippedRunRevivalTest extends ChecksWaitFixture {

    /** Round 1 on {@code HEAD} waited, read red and was skipped. */
    private ChecksWait skipped() {
        requestRun(HEAD);
        verdict = red("TEST-java-kotlin");
        wake(HEAD);
        assertEquals(ReviewState.Status.CANCELLED, state.status());
        ChecksWait row = waits.rowOf(REVIEW_ID);
        assertEquals(ChecksWait.Stage.SKIPPED, row.stage());
        return row;
    }

    private void wake(String head) {
        resolver().wake(REPOSITORY_ID, new ChecksChanged(REPO, head));
    }

    private List<RecordCommand.RequestReview> requests() {
        return recorded.stream().filter(RecordCommand.RequestReview.class::isInstance)
                .map(RecordCommand.RequestReview.class::cast).toList();
    }

    @Test
    void aGreenReRunsWebhookReviewsTheSkippedHeadAgain() {
        ChecksWait skip = skipped();
        verdict = green();
        wake(HEAD);
        RecordCommand.RequestReview revived = requests().getLast();
        assertEquals(new RecordCommand.RequestReview(HEAD, SkippedRunRevival.TRIGGER, true), revived);
        assertEquals(skip.round() + 1, round(), "a new round, through the aggregate");
        assertEquals(1, clearedClaims, "the worker's cached result is cleared, as a dashboard Re-run clears it");
        assertTrue(notes.contains(SkippedRunRevival.NOTE), notes.toString());
        ChecksWait next = waits.rowOf(REVIEW_ID);
        assertEquals(ChecksWait.Stage.WAITING, next.stage(), "the new round waits for its own checks");
        assertTrue(next.untrusted(), "the fork flag carries over");
        wake(HEAD);
        assertEquals(List.of(HEAD), fetches().stream().map(fetch -> fetch.commit()).toList());
        assertEquals(ChecksWait.Stage.STARTED, waits.rowOf(REVIEW_ID).stage());
    }

    /** The re-run's webhook was lost: the sweep reads the skipped head again and reviews it. */
    @Test
    void theSweepRevivesAGreenSkippedHeadWithoutAWebhook() {
        skipped();
        verdict = green();
        sweep().sweep();
        sweep().sweep();
        assertEquals(1, fetches().size());
        assertEquals(SkippedRunRevival.TRIGGER, requests().getLast().trigger());
    }

    @Test
    void aSkippedHeadThatStaysRedStaysSkipped() {
        skipped();
        wake(HEAD);
        sweep().sweep();
        assertEquals(1, requests().size(), "no new round");
        assertEquals(1, skips(), "no second skip");
        assertEquals(ChecksWait.Stage.SKIPPED, waits.rowOf(REVIEW_ID).stage());
        assertTrue(fetches().isEmpty());
    }

    /** Pending (a re-run still running) is not green: the skip stands until a read says green. */
    @Test
    void aPendingReadOfASkippedHeadRevivesNothing() {
        skipped();
        verdict = ChecksVerdict.PENDING;
        wake(HEAD);
        assertEquals(1, requests().size());
    }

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
        assertEquals(2, requests().size(), "round 1 and the dashboard's Re-run only");
        assertEquals(0, clearedClaims);
    }

    @Test
    void aNewCommitAfterTheSkipLeavesNothingToRevive() {
        ChecksWait skip = skipped();
        requestRun(NEXT_HEAD);
        verdict = green();
        int readsBefore = reads.size();
        resolver().reconsider(skip);
        wake(HEAD);
        assertEquals(List.of(HEAD, NEXT_HEAD), requests().stream().map(RecordCommand.RequestReview::commit).toList());
        assertEquals(readsBefore, reads.size(), "no forge read for a head the review moved past");
    }

    /** A close after a skip appends nothing to the cancelled aggregate; the review row's state refuses the revival. */
    @Test
    void aClosedPullRequestIsNotRevived() {
        skipped();
        prState = "MERGED";
        verdict = green();
        wake(HEAD);
        assertEquals(1, requests().size());
        assertEquals(ChecksWait.Stage.SKIPPED, waits.rowOf(REVIEW_ID).stage());
    }

    @Test
    void anArchivedReviewIsNotReadOrRevived() {
        skipped();
        archived = true;
        int readsBefore = reads.size();
        verdict = green();
        wake(HEAD);
        assertEquals(readsBefore, reads.size(), "no forge read for an archived review");
        assertEquals(1, requests().size());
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
        assertEquals(ChecksWait.Stage.SKIPPED, waits.rowOf(REVIEW_ID).stage());
        assertEquals(ReviewState.Status.CANCELLED, state.status());
        verdict = green();
        resolver().reconsider(first);
        assertEquals(2, requests().size(), "round 1 and its revival only");
    }

    /** No usable reviewer account: nothing is admitted, and the skip stays for a later read once one is selected. */
    @Test
    void aReviewWithNoReviewerAccountIsNotRevived() {
        skipped();
        hasReviewerAccount = false;
        verdict = green();
        wake(HEAD);
        assertEquals(1, requests().size());
        assertEquals(ChecksWait.Stage.SKIPPED, waits.rowOf(REVIEW_ID).stage());
    }

    /** Archived between the read and the revival: the revival checks again and admits nothing. */
    @Test
    void aReviewArchivedAfterTheReadIsNotRevived() {
        ChecksWait skip = skipped();
        archived = true;
        assertFalse(revival().revive(skip));
        assertEquals(1, requests().size());
    }

    /** Past the recheck window the sweep stops reading a skipped head; a webhook still revives it. */
    @Test
    void theSweepStopsReadingASkippedHeadAfterItsWindow() {
        skipped();
        waits.age(REVIEW_ID, ChecksWaitDecision.RECHECK_WINDOW.plus(Duration.ofMinutes(1)));
        verdict = green();
        int readsBefore = reads.size();
        sweep().sweep();
        assertEquals(readsBefore, reads.size());
        assertEquals(1, requests().size());
        wake(HEAD);
        assertEquals(2, requests().size(), "the webhook revives it at any age");
    }

    /** "Start review" turned Immediately after the skip: the revived round starts at once with a fresh credential. */
    @Test
    void aRevivalAfterStartReviewTurnedImmediatelyStartsAtOnce() {
        skipped();
        setting = StartReview.IMMEDIATELY;
        verdict = green();
        wake(HEAD);
        assertEquals(1, fetches().size());
        assertEquals("TEST-packed-at-revival", fetches().getFirst().scmCredential());
        assertEquals(HEAD, fetches().getFirst().commit());
    }
}
