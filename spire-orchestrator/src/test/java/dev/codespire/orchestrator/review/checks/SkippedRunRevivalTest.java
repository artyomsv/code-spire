package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.orchestrator.repository.StartReview;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A skipped head whose checks pass on a CI re-run is reviewed again with no person in the loop (spired.dev, PR 530:
 * a CodeQL job failed on a network fault, passed on its re-run, and the review stayed "Skipped: checks failed").
 * The webhook of the re-run's suite, or the sweep when that webhook is lost, reads the skipped head; green revives it
 * through the aggregate as a new round, which follows the current Start review setting.
 */
class SkippedRunRevivalTest extends SkippedRunFixture {

    @Test
    void aGreenReRunsWebhookReviewsTheSkippedHeadAgain() {
        ChecksWait skip = skipped();
        verdict = green();
        wake(HEAD);
        assertEquals(List.of(new RecordCommand.ReviveReview(HEAD, skip.round(), ChecksWaitStatus.CHECKS_FAILED)),
                revivals());
        assertEquals(skip.round() + 1, round(), "a new round, through the aggregate");
        assertEquals(List.of(HEAD), clearedClaims, "the worker's claims on that head are cleared");
        assertTrue(notes.contains(SkippedRunRevival.NOTE), notes.toString());
        assertEquals(List.of(HEAD + "#" + (skip.round() + 1)), headers, "the header names the revived head");
        ChecksWait next = waits.rowOf(REVIEW_ID);
        assertEquals(ChecksWait.Stage.WAITING, next.stage(), "the new round waits for its own checks");
        assertEquals(skip.round() + 1, next.round());
        assertTrue(next.untrusted(), "the fork flag carries over");
        wake(HEAD);
        assertEquals(List.of(HEAD), fetches().stream().map(ActionCommand.FetchDiff::commit).toList());
        assertEquals(ChecksWait.Stage.STARTED, stage());
    }

    /** The re-run's webhook was lost: the sweep reads the skipped head again and reviews it. */
    @Test
    void theSweepRevivesAGreenSkippedHeadWithoutAWebhook() {
        skipped();
        verdict = green();
        sweep().sweep();
        sweep().sweep();
        assertEquals(1, fetches().size());
        assertEquals(1, revivals().size());
    }

    @Test
    void aSkippedHeadThatStaysRedStaysSkipped() {
        skipped();
        wake(HEAD);
        sweep().sweep();
        assertEquals(1, runRequests().size(), "no new round");
        assertEquals(1, skips(), "no second skip");
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
        assertTrue(fetches().isEmpty());
    }

    /** Pending (a re-run still running) is not green: the skip stands until a read says green. */
    @Test
    void aPendingReadOfASkippedHeadRevivesNothing() {
        skipped();
        verdict = ChecksVerdict.PENDING;
        wake(HEAD);
        assertEquals(1, runRequests().size());
    }

    /** The forge says the pull request is closed in the very read that is green: a lost close webhook starts nothing. */
    @Test
    void aGreenReadOfAClosedPullRequestRevivesNothing() {
        skipped();
        verdict = green().in(PullRequestPhase.CLOSED);
        wake(HEAD);
        assertTrue(revivals().isEmpty());
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
    }

    /**
     * One wake reads the waiting rows and the skipped rows before acting on either: a wait this webhook skips is never
     * read again as a skipped row in the same wake.
     */
    @Test
    void aWaitSkippedByAWebhookIsNotReadAgainInTheSameWake() {
        requestRun(HEAD);
        verdict = red("TEST-java-kotlin");
        int readsBefore = reads.size();
        wake(HEAD);
        assertEquals(readsBefore + 1, reads.size());
    }

    /** Two resolvers read the same green skip: the claim lets one revive it. */
    @Test
    void aSkipIsRevivedOnceByTwoResolvers() {
        ChecksWait skip = skipped();
        verdict = green();
        duringRead = () -> resolver().reconsider(skip);
        resolver().reconsider(skip);
        assertEquals(1, revivals().size());
        assertEquals(1, rechecks.revivalsClaimed);
    }

    /** Past the recheck window the sweep stops reading a skipped head; a webhook still revives it. */
    @Test
    void theSweepStopsReadingASkippedHeadAfterItsWindow() {
        skipped();
        waits.age(REVIEW_ID, AutomaticRestart.DEFAULT.window().plus(Duration.ofMinutes(1)));
        verdict = green();
        int readsBefore = reads.size();
        sweep().sweep();
        assertEquals(readsBefore, reads.size());
        assertTrue(revivals().isEmpty());
        wake(HEAD);
        assertEquals(1, revivals().size(), "the webhook revives it at any age");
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
        assertEquals(ChecksWait.Stage.REVIVED, stage(), "the revival is complete; the sweep has nothing to finish");
    }
}
